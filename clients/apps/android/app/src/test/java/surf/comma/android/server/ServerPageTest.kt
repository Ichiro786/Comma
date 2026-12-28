package surf.comma.android.server

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import surf.comma.android.R
import surf.comma.android.auth.AuthGraph
import surf.comma.android.auth.MemorySessions
import surf.comma.android.auth.TestAuthRepository
import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h880dp-night-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServerPageTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val mine = (ServerAddress.parse("comma.example.org") as ServerAddress.Good).address.server
    private val server = FakeServer()
    private var restarts = 0

    @Before fun prepare() {
        AuthGraph.install(TestAuthRepository(MemorySessions()), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        Servers.reload()
        ServerPage.checks = { ServerCheck(server.client) }
        ServerSwitch.restart = { restarts++ }
    }

    @After fun restore() {
        Servers.choose(context, Servers.builtIn)
        Servers.reload()
    }

    private fun page(block: (ActivityController<ServerActivity>) -> Unit) =
        Robolectric.buildActivity(ServerActivity::class.java).use {
            shown = it
            it.setup()
            settle()
            block(it)
        }
    private var shown: ActivityController<ServerActivity>? = null

    private fun frames(count: Int) = repeat(count) {
        Thread.sleep(2)
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
    }

    /** Lets motion end, and every check that is on its way answer: those run on threads of their own. */
    private fun settle() {
        frames(40)
        waitUntil { shown?.let { "Checking" in said(it) } != true }
    }

    private fun waitUntil(condition: () -> Boolean) {
        for (round in 1..500) if (condition()) return else frames(5)
    }

    private fun texts(root: View): List<String> = when {
        !root.isShown -> emptyList()
        root is TextView -> listOf(root.text.toString())
        root is ViewGroup -> (0 until root.childCount).flatMap { texts(root.getChildAt(it)) }
        else -> emptyList()
    }
    private fun said(c: ActivityController<ServerActivity>) = texts(c.get().window.decorView).joinToString("\n")
    private fun view(c: ActivityController<ServerActivity>, id: Int): View? = c.get().window.decorView.findViewById(id)
    private fun row(c: ActivityController<ServerActivity>, text: String): View {
        fun find(v: View): View? = if (v is TextView && v.text.toString() == text) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return generateSequence(find(c.get().window.decorView)) { it.parent as? View }.first { it.hasOnClickListeners() }
    }

    private fun check(c: ActivityController<ServerActivity>, address: String) {
        row(c, "Server address").performClick()
        settle()
        val field = c.get().window.decorView.findViewById<EditText>(R.id.server_enter)
        field.setText(address)
        view(c, R.id.settings_dialog_confirm)!!.performClick()
        settle()
    }

    private fun shoot(c: ActivityController<ServerActivity>, name: String) {
        val decor = c.get().window.decorView
        val shot = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(c.get().window, android.graphics.Rect(0, 0, decor.width, decor.height), shot, {}, Handler(Looper.getMainLooper()))
        settle()
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun aCheckedServerCanBeSwitchedToAfterAPlainWarning() = page { c ->
        assertNull("nothing to switch to before a check", view(c, R.id.server_switch))
        check(c, "example.org")
        waitUntil { "Email code" in said(c) }
        assertTrue(said(c), "Email code" in said(c))
        assertTrue("says how Google is turned on", "comma.google_auth.android_client_ids" in said(c))
        shoot(c, "server-checked")
        view(c, R.id.server_switch)!!.performClick()
        settle()
        assertTrue(said(c), "own account and data" in said(c))
        shoot(c, "server-switch")
        assertEquals("not before it is confirmed", 0, restarts)
        view(c, R.id.settings_dialog_confirm)!!.performClick()
        settle()
        assertEquals(1, restarts)
        Servers.reload()
        assertEquals(mine, Servers.current(context))
    }

    @Test fun aFailedPartIsNamedAndNothingSwitches() = page { c ->
        server.answers["api.example.org"] = UnknownHostException()
        check(c, "comma.example.org")
        waitUntil { "Check again" in said(c) }
        assertTrue(said(c), "api.example.org was not found" in said(c))
        assertNull(view(c, R.id.server_switch))
        shoot(c, "server-failed")
        // Put right, the same check passes.
        server.answers.clear()
        row(c, "Check again").performClick()
        waitUntil { view(c, R.id.server_switch) != null }
        assertFalse(said(c), "was not found" in said(c))
        assertTrue(view(c, R.id.server_switch)!!.isShown)
    }

    /** A chosen server that is down stays the one connected to; the way back is the person's to take, in one tap. */
    @Test fun aServerThatIsDownIsNotReplacedBehindThePersonsBack() {
        Servers.choose(context, mine)
        Servers.reload()
        server.answers["api.example.org"] = FakeServer.Reply(503, "", "text/plain")
        page { c ->
            assertTrue(said(c), "answered with error 503" in said(c))
            assertEquals(mine, Servers.current(context))
            assertEquals(setOf("api.example.org"), server.asked.map { it.url.host }.toSet())
            assertEquals(0, restarts)
            view(c, R.id.server_back)!!.performClick()
            settle()
            assertEquals(1, restarts)
            Servers.reload()
            assertFalse(Servers.current(context).custom)
        }
    }

    /** Someone sent here by a refused Google sign-in finds what to do without checking the server again. */
    @Test fun aConnectedServerWithoutGoogleSaysHowToTurnItOn() {
        Servers.choose(context, mine)
        Servers.reload()
        page { c ->
            waitUntil { context.packageName in said(c) }
            assertTrue(said(c), "comma.google_auth.android_client_ids" in said(c) && context.packageName in said(c))
        }
    }

    @Test fun anAddressThatCannotWorkIsRefusedInTheField() = page { c ->
        row(c, "Server address").performClick()
        settle()
        c.get().window.decorView.findViewById<EditText>(R.id.server_enter).setText("http://comma.example.org")
        settle()
        assertTrue(said(c), "needs HTTPS" in said(c))
        assertFalse(view(c, R.id.settings_dialog_confirm)!!.isEnabled)
    }
}
