package surf.comma.android.server

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import surf.comma.android.BuildConfig
import surf.comma.android.core.CoreGraph
import surf.comma.android.core.Sealer
import surf.comma.android.core.SessionCustody
import surf.comma.android.core.StoredCredential
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ServersTest {
    private val context = org.robolectric.RuntimeEnvironment.getApplication()
    private val mine = (ServerAddress.parse("comma.example.org") as ServerAddress.Good).address.server
    private val other = (ServerAddress.parse("comma.example.net") as ServerAddress.Good).address.server
    private object Plain : Sealer {
        override fun seal(plaintext: ByteArray) = plaintext
        override fun open(sealed: ByteArray) = sealed
    }

    @Before fun fresh() = Servers.reload()
    @After fun restore() {
        Servers.choose(context, Servers.builtIn)
        Servers.reload()
    }

    /** As a switch does: the choice is written, and the next process reads it. */
    private fun use(server: CommaServer) {
        assertTrue(Servers.choose(context, server))
        Servers.reload()
    }

    @Test fun theBuildsOwnServerKeepsThePlacesItAlwaysHad() {
        assertEquals(BuildConfig.BACKEND_BASE_URL, Servers.current(context).api)
        assertEquals(context.noBackupFilesDir, Servers.noBackupFiles(context))
        assertEquals(context.cacheDir, Servers.cache(context))
        Servers.preferences(context, "message_reactions").edit().putString("a", "1").commit()
        assertEquals("1", context.getSharedPreferences("message_reactions", 0).getString("a", null))
    }

    @Test fun aChosenServerStaysChosenAndIsTheOnlyOneCalled() {
        use(mine)
        assertEquals("https://api.example.org", Servers.current(context).api)
        assertEquals("comma.example.org", Servers.current(context).host)
        // Going back is one step, and the address is offered again.
        use(Servers.builtIn)
        assertEquals(BuildConfig.BACKEND_BASE_URL, Servers.current(context).api)
        assertEquals("https://comma.example.org", Servers.suggestion(context))
    }

    @Test fun aChoiceTakesEffectOnlyInTheNextProcess() {
        val before = Servers.current(context)
        Servers.choose(context, mine)
        assertEquals(before, Servers.current(context))
    }

    @Test fun noServerSeesWhatAnotherKept() {
        val servers = listOf(Servers.builtIn, mine, other)
        for (server in servers) {
            use(server)
            assertNull(Servers.preferences(context, "model_favourites").getString("who", null))
            assertFalse(File(CoreGraph.downloads(context), "f").exists())
            Servers.preferences(context, "model_favourites").edit().putString("who", server.host).commit()
            File(CoreGraph.downloads(context).apply { mkdirs() }, "f").writeText(server.host)
        }
        for (server in servers) {
            use(server)
            assertEquals(server.host, Servers.preferences(context, "model_favourites").getString("who", null))
            assertEquals(server.host, File(CoreGraph.downloads(context), "f").readText())
        }
        assertEquals(3, servers.map { use(it); Servers.cache(context).path }.toSet().size)
    }

    /** The session is the thing that must never cross: one server's token is not offered to the other. */
    @Test fun aSessionStaysWithItsServerThroughASwitchAndBack() {
        fun custody() = SessionCustody(File(Servers.noBackupFiles(context), "credentials.bin"), Plain, Servers.current(context).api)
        fun signIn(user: String) = custody().adoptEarlier(StoredCredential("token-of-$user", Servers.current(context).api, "session", user,
            "a@example.org", System.currentTimeMillis() / 1000 + 3600))
        use(Servers.builtIn)
        signIn("first")
        use(mine)
        assertNull(custody().identity())
        signIn("second")
        assertEquals("second", custody().identity()?.userId)
        use(Servers.builtIn)
        val back = custody()
        assertEquals("first", back.identity()?.userId)
        assertNotEquals(SessionCustody.canonicalAudience(mine.api), back.audience)
    }
}
