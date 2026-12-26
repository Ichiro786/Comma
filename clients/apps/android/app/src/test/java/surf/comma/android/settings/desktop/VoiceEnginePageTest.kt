package surf.comma.android.settings.desktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import java.io.File
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.R
import surf.comma.android.voice.GeminiKeyProblem
import surf.comma.android.voice.GeminiKeyRefused
import surf.comma.android.voice.GeminiModel
import surf.comma.android.voice.VoiceEngine
import surf.comma.android.voice.VoiceEngines

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-night-420dpi")
class VoiceEnginePageTest {
    private val h = DesktopHarness()
    private lateinit var controller: org.robolectric.android.controller.ActivityController<ComponentActivity>
    private lateinit var activity: ComponentActivity
    private lateinit var engines: VoiceEngines

    @Before fun start() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Chat)
        activity = controller.setup().get()
        // One per process, and each test is an app of its own.
        VoiceEngines::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        engines = VoiceEngines.get(activity)
        engines.settings = surf.comma.android.voice.VoiceEngineSettings()
    }

    @After fun stop() {
        engines.settings = surf.comma.android.voice.VoiceEngineSettings()
        File(activity.noBackupFilesDir, "gemini-key.bin").delete()
        controller.pause().stop().destroy()
    }

    private fun find(root: View, text: String): View? = when {
        root.visibility != View.VISIBLE -> null
        root is TextView && root.text.toString() == text -> root
        root is ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { find(root.getChildAt(it), text) }
        else -> null
    }

    private fun tap(root: View, text: String) {
        var at: View? = checkNotNull(find(root, text)) { text }
        while (at != null && !at.hasOnClickListeners()) at = at.parent as? View
        checkNotNull(at).performClick()
        settle()
    }

    private fun settle() = repeat(3) { ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS) }

    private fun show(page: VoiceEnginePage): View = page.view.also { activity.setContentView(it); settle() }

    private fun shoot(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap).apply { drawColor(activity.getColor(R.color.token_bg_primary)) })
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `Gemini asks for a key first and says who receives the chat`() {
        val page = show(VoiceEnginePage(desktopContext(activity, h), h.scope, engines))
        tap(page, activity.getString(R.string.voice_engine_gemini))
        assertEquals(VoiceEngine.GEMINI, engines.settings.engine)
        assertTrue(find(page, activity.getString(R.string.voice_engine_key_footer)) != null)
        assertFalse(engines.callsWithoutComma)
        shoot(page, "voice-engine-key")
        File(activity.noBackupFilesDir, "gemini-key.bin").writeText("sealed")
        engines.settings = engines.settings.copy(model = GeminiModel("models/gemini-live", "Gemini Live Flash"))
        val saved = show(VoiceEnginePage(desktopContext(activity, h), h.scope, engines))
        assertTrue(find(saved, activity.getString(R.string.voice_engine_share_detail)) != null)
        assertTrue(find(saved, "Gemini Live Flash") != null)
        assertTrue(engines.callsWithoutComma)
        shoot(saved, "voice-engine-gemini")
    }

    private fun answering(code: Int, body: String) = Call.Factory { request ->
        OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
        }.build().newCall(request)
    }

    @Test fun `a refused key says why`() {
        fun problem(code: Int, body: String, key: String = "k") = assertThrows(GeminiKeyRefused::class.java) {
            VoiceEngines.listGeminiModels(answering(code, body), "https://a.test/", key)
        }.problem
        assertEquals(GeminiKeyProblem.REJECTED, problem(400, """{"error":{"message":"API key not valid."}}"""))
        assertEquals(GeminiKeyProblem.QUOTA, problem(429, "{}"))
        assertEquals(GeminiKeyProblem.UNREACHABLE, problem(503, "{}"))
        assertEquals(GeminiKeyProblem.NO_LIVE_MODEL, problem(200, "{}"))
        assertEquals(GeminiKeyProblem.REJECTED, problem(200, "{}", key = "has space"))
    }
}
