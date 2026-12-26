package surf.comma.android.chat.live

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.R
import surf.comma.android.auth.AuthGraph
import surf.comma.android.auth.AuthRepository
import surf.comma.android.auth.AuthState
import surf.comma.android.auth.MemorySessions
import surf.comma.android.auth.TestAuthRepository
import surf.comma.android.auth.TestSessionCore
import surf.comma.android.auth.awaitState
import surf.comma.android.chat.render.ChatMessageCell
import surf.comma.android.chat.render.ChatTimelineView
import surf.comma.android.conversation.AuthConversationSessions
import surf.comma.android.conversation.ChatView
import surf.comma.android.conversation.FakeChatViewCore
import surf.comma.android.media.MediaComponents
import surf.comma.android.ui.composer.ComposerView
import surf.comma.android.ui.widget.LiquidGlass
import java.io.File
import java.util.concurrent.TimeUnit

/** Answering a message by a swipe and reacting to one from its menu, from the finger to what the core is handed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-night-xxhdpi")
class ReplyAndReactTest {
    private val sessions = MemorySessions()
    private val session = TestSessionCore(sessions)
    private val core = FakeChatViewCore().apply { accept = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var auth: AuthRepository
    private lateinit var chat: ChatView
    private lateinit var screen: LiveChatScreen
    private lateinit var activity: ComponentActivity
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val density get() = activity.resources.displayMetrics.density

    @Before fun start() {
        LiquidGlass.enabled = true
        // Springs left by an earlier test in this process would tick on its frames, not on this window's.
        Class.forName("androidx.dynamicanimation.animation.AnimationHandler").getDeclaredField("sAnimatorHandler")
            .apply { isAccessible = true }.let { (it.get(null) as ThreadLocal<*>).remove() }
        AuthGraph.install(TestAuthRepository(sessions, core = session), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        auth = AuthGraph.get(RuntimeEnvironment.getApplication())
        val media = MediaComponents(RuntimeEnvironment.getApplication(), auth, null, "https://api.test/", scope) { null }
        runBlocking { auth.start(); auth.awaitState<AuthState.Login>() }
        session.user = "alice"
        runBlocking {
            auth.sendCode("alice@example.test")
            auth.awaitState<AuthState.Login> { it.challengeId != null }
            auth.verify("123456")
            auth.awaitState<AuthState.Connected>()
        }
        chat = ChatView(AuthConversationSessions(auth), core, io = Dispatchers.Unconfined).also { it.start() }
        core.show(messages())
        activity = controller.get()
        activity.setTheme(R.style.Theme_Chat)
        controller.create()
        chat.setForeground(true)
        screen = LiveChatScreen(activity, chat, auth.state, retrySession = {}, onOpenAccount = {}, router = true, embedded = false, media = media)
        activity.setContentView(screen.root)
        screen.bind()
        controller.start().resume().visible()
        settle()
    }

    @After fun stop() {
        controller.pause().stop().destroy()
        screen.release()
        chat.close()
        scope.cancel()
        LiquidGlass.enabled = false
    }

    private fun message(seq: Long, actor: String, text: String) = JSONObject().put("message_id", "msg_$seq").put("seq", seq)
        .put("actor_type", actor).put("created_at", 1_700_000_000_000L + seq)
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        .apply { if (actor == "agent") put("agent_id", "agt_1") }

    private fun messages(vararg more: JSONObject) = listOf(
        message(1, "user", "When does the ferry leave?"),
        message(2, "agent", "The **last** ferry leaves at 18:40 from pier 3."),
        message(3, "user", "Thanks"),
    ) + more

    private fun settle() = repeat(60) {
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        activity.window.decorView.viewTreeObserver.dispatchOnPreDraw()
    }

    private fun views(root: View = activity.window.decorView): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }

    private val timeline get() = views(screen.root).filterIsInstance<ChatTimelineView>().first()
    private val composer get() = views(screen.root).filterIsInstance<ComposerView>().single()
    private fun cell(words: String) = views(timeline).filterIsInstance<ChatMessageCell>()
        .single { it.contentDescription?.contains(words) == true }
    private fun shows(text: String) = views().any { it is TextView && it.isShown && it.text.contains(text) }
    private fun described(text: String) = views().first { it.isShown && it.contentDescription?.toString() == text }

    /** Touches the timeline at [x], [y] in its own coordinates. */
    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        timeline.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun swipe(cell: View, dp: Int, fromX: Float = 120 * density) {
        val y = cell.top + cell.height / 2f
        touch(MotionEvent.ACTION_DOWN, fromX, y)
        for (step in 1..10) touch(MotionEvent.ACTION_MOVE, fromX + dp * density * step / 10, y)
        touch(MotionEvent.ACTION_UP, fromX + dp * density, y)
        settle()
    }

    private fun send(text: String): JSONObject {
        composer.field.setText(text)
        described(activity.getString(R.string.composer_send)).performClick()
        settle()
        return core.sends.last()
    }

    private fun hold(cell: ChatMessageCell) {
        val x = 60 * density
        touch(MotionEvent.ACTION_DOWN, cell.left + x, cell.top + cell.height / 2f)
        ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS)
        touch(MotionEvent.ACTION_UP, cell.left + x, cell.top + cell.height / 2f)
        settle()
    }

    private fun shot(name: String) {
        val decor = activity.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(activity.window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, result)
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `a swipe past the threshold answers the message, and the next message quotes it`() {
        swipe(cell("ferry leaves"), dp = 100)
        assertEquals("the row is home again", 0f, cell("ferry leaves").translationX, 0.5f)
        assertTrue(shows("The last ferry leaves at 18:40"))
        shot("reply-bar")
        val sent = send("Book two seats")
        assertEquals("Book two seats", sent.getString("text"))
        assertEquals("The last ferry leaves at 18:40 from pier 3.", sent.getJSONArray("quotes").getString(0))
        assertNull("the reply went with it", composer.reply)
        shot("reply-sent")
        assertFalse(send("And a taxi").has("quotes"))
    }

    @Test fun `a short swipe, one along the left edge and a cancelled reply quote nothing`() {
        swipe(cell("ferry leaves"), dp = 45)
        assertNull(composer.reply)
        swipe(cell("ferry leaves"), dp = 150, fromX = 10 * density)
        assertNull(composer.reply)
        swipe(cell("ferry leaves"), dp = 100)
        assertTrue(composer.reply != null)
        described(activity.getString(R.string.composer_reply_cancel)).performClick()
        settle()
        assertFalse(send("Book two seats").has("quotes"))
    }

    @Test fun `the page's sidebar keeps the edge and the gaps, and messages keep the rest`() {
        val row = cell("ferry leaves")
        val y = row.top + row.height / 2f
        assertTrue(timeline.ownsHorizontalDragAt(120 * density, y))
        assertFalse(timeline.ownsHorizontalDragAt(10 * density, y))
        assertFalse(timeline.ownsHorizontalDragAt(120 * density, timeline.height - 4 * density))
    }

    @Test fun `a reaction chosen from the menu shows on the message and goes with the next one, once`() {
        hold(cell("ferry leaves"))
        shot("reaction-menu")
        described(activity.getString(R.string.reaction_add, "👍")).performClick()
        settle()
        assertTrue(activity.getString(R.string.reaction_yours, "👍") in cell("ferry leaves").contentDescription)
        assertTrue("a reaction alone sends nothing", core.sends.isEmpty())
        shot("reaction-chip")
        val told = send("Book two seats").getJSONArray("reactions")
        assertEquals(1, told.length())
        assertEquals("👍", told.getJSONObject(0).getString("emoji"))
        assertEquals("agent", told.getJSONObject(0).getString("author"))
        assertTrue("ferry leaves" in told.getJSONObject(0).getString("excerpt"))
        assertFalse(send("And a taxi").has("reactions"))

        // Taken back, the Agent hears of that too.
        hold(cell("ferry leaves"))
        described(activity.getString(R.string.reaction_remove_named, "👍")).performClick()
        settle()
        assertFalse("👍" in cell("ferry leaves").contentDescription)
        assertFalse(send("Never mind").getJSONArray("reactions").getJSONObject(0).has("emoji"))
    }

    @Test fun `every emoji is a tap away, and searching narrows them`() {
        hold(cell("Thanks"))
        described(activity.getString(R.string.reaction_more)).performClick()
        settle()
        val rows = { views().filter { it.javaClass.simpleName == "EmojiRow" && it.isShown }.toList() }
        // The list is read off the main thread.
        for (wait in 1..50) { if (rows().isNotEmpty()) break; Thread.sleep(50); settle() }
        assertTrue(rows().size > 5)
        shot("emoji-sheet")
        views().filterIsInstance<android.widget.EditText>().last { it.isShown }.setText("ferry")
        settle()
        val row = rows().single()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0L, 0L, action, 10 * density, 20 * density, 0)
            row.dispatchTouchEvent(event)
            event.recycle()
        }
        settle()
        assertTrue(activity.getString(R.string.reaction_yours, "⛴️") in cell("Thanks").contentDescription)
    }

    @Test fun `a command goes alone and the reply waits for the next words`() {
        swipe(cell("ferry leaves"), dp = 100)
        assertFalse(send("/compact").has("quotes"))
        assertTrue(send("Book two seats").has("quotes"))
    }
}
