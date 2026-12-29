package surf.comma.android.settings.desktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File

// Settings on a self-hosted server with no model and no Google app. Invented test data only.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-night-420dpi")
class SelfHostSettingsTest {
    private val h = DesktopHarness()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private lateinit var activity: ComponentActivity

    @Before fun start() {
        controller.get().setTheme(R.style.Theme_Chat)
        activity = controller.setup().get()
    }

    @After fun stop() {
        h.owner.cancel()
        controller.pause().stop().destroy()
    }

    private val quotum = json(
        "id" to "quotum", "name" to "Quotum", "keySource" to "custom", "baseUrl" to true,
        "discover" to json("protocol" to "chat_completions"),
        "defaults" to json(
            "baseUrl" to "https://api.quotum.org/v1",
            "model" to "officina-deepseek-v4-1-flash-1214-uncensored",
            "idempotencyKey" to true,
        ),
    )

    private fun noModel() = json(
        "workspace" to "wsp_test", "error" to false,
        "catalog" to json("sources" to json("custom" to json("name" to "Custom"))),
        "presets" to JSONArray().put(quotum),
        "profiles" to JSONArray(), "models" to JSONArray(),
        "agents" to json(
            "agents" to json("router" to json("agent_id" to "agt_1", "unavailable" to "workspace_agent_model_unavailable")),
            "task_model" to json("selection" to json("kind" to "builtin"), "unavailable" to "workspace_agent_model_unavailable"),
        ),
    )

    @Test fun `a server with no model says so and offers to add an account`() {
        h.core.publish("models", noModel())
        val page = show(ModelsPage(desktopContext(activity, h)).view)
        val shown = texts(page)
        assertTrue(shown.toString(), shown.containsAll(listOf(
            "No model", "No model yet. Add a model account to chat.", activity.getString(R.string.ds_models_add_account))))
        assertFalse(shown.toString(), activity.getString(R.string.ds_models_default) in shown)
        shot(page, "settings-no-model")
    }

    @Test fun `the Quotum preset needs only its key, says what the provider refused, and adds the profile`() {
        h.core.publish("models", noModel())
        h.core.on("models.testProfile") { json("ok" to false, "reason" to "payment_required", "status" to 402) }
        h.core.on("models.createProfile") { JSONObject() }
        val model = ModelsModel(h.scope).apply { follow() }
        val page = show(AddModelAccountPage(desktopContext(activity, h), model, provider = "quotum").view)
        val key = field(page, activity.getString(R.string.ds_api_key))
        key.setText("test-key-0123456789")
        settle()
        assertTrue("the key is masked", key.transformationMethod is android.text.method.PasswordTransformationMethod)

        tap(page, "Test connection")
        assertTrue(texts(page).toString(), "The provider asks for payment or more quota (402)." in texts(page))
        shot(page, "quotum-preset")
        tap(page, activity.getString(R.string.ds_models_connect_account))

        val tested = h.core.called("models.testProfile").single()
        val created = h.core.called("models.createProfile").single()
        for (sent in listOf(tested, created)) {
            assertEquals("https://api.quotum.org/v1", sent.getString("base_url"))
            assertEquals("chat_completions", sent.getString("protocol"))
            assertEquals("test-key-0123456789", sent.getString("api_key"))
            assertTrue(sent.getBoolean("idempotency_key"))
        }
        assertEquals("officina-deepseek-v4-1-flash-1214-uncensored", tested.getString("model"))
        assertEquals("officina-deepseek-v4-1-flash-1214-uncensored", created.getJSONArray("models").getString(0))
        assertEquals("custom", created.getString("source"))
    }

    @Test fun `a plugin the server has not set up says so instead of connecting`() {
        h.core.publish("plugins", json(
            "status" to "ready", "workspace" to "wsp_test",
            "plugins" to JSONArray().put(json(
                "id" to "google", "name" to "Google Workspace", "summary" to "Gmail, Calendar and Drive",
                "brand" to "google", "installed" to false, "locked" to false, "activity" to "idle",
                "serverSetup" to "missing",
            )),
        ))
        val model = PluginsModel(h.scope).also { it.follow() }
        val context = desktopContext(activity, h)
        val list = show(PluginsPage(context).view)
        assertTrue(texts(list).toString(), "Not set up on this server" in texts(list))
        shot(list, "plugins-not-configured")

        val detail = show(PluginDetailPage(context, model, "google").view)
        val shown = texts(detail)
        assertTrue(shown.toString(), "Not set up on this server" in shown)
        assertFalse(shown.toString(), activity.getString(R.string.ds_plugins_connect) in shown)
        shot(detail, "plugin-detail-not-configured")
    }

    @Test fun `header lines are named values`() {
        assertEquals(mapOf("X-Team" to "blue", "X-Trace" to "a: b"), ModelAccounts.headers("X-Team: blue\n\n X-Trace : a: b "))
        assertEquals(emptyMap<String, String>(), ModelAccounts.headers(""))
        assertEquals(null, ModelAccounts.headers("X-Team blue"))
    }

    private fun texts(view: View): List<String> = buildList {
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && v.text.isNotEmpty()) add(v.text.toString())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
    }

    private fun all(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(all(view.getChildAt(i)))
    }

    private fun field(root: View, hint: String) = all(root).filterIsInstance<EditText>().first { it.hint?.toString() == hint }

    private fun tap(root: View, text: String) {
        var view: View? = all(root).filterIsInstance<TextView>().first { it !is EditText && it.text.toString() == text }
        while (view != null && !view.hasOnClickListeners()) view = view.parent as? View
        view!!.performClick()
        settle()
    }

    private fun settle() = repeat(3) { ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS) }

    private fun show(view: View): View {
        activity.setContentView(view)
        settle()
        return view
    }

    private fun shot(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap).apply { drawColor(activity.getColor(R.color.token_bg_primary)) })
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
