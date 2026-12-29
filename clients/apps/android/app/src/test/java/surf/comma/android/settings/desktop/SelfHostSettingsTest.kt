package surf.comma.android.settings.desktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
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
import surf.comma.android.scroll.widget.ScrollContainer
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

    @Test fun `the whole provider list scrolls, down to Quotum at its end`() {
        val names = listOf("OpenAI", "Anthropic", "Google", "xAI", "Mistral", "DeepSeek", "Qwen", "Kimi", "Z.ai", "MiniMax",
            "Xiaomi", "Ant Ling", "Qwen (China)", "Kimi (China)", "Z.ai Coding (China)", "MiniMax (China)", "OpenRouter",
            "Vercel AI Gateway", "OpenCode", "OpenCode Go", "Cloudflare AI Gateway", "Azure OpenAI", "Groq", "Together",
            "Fireworks", "Cerebras", "Hugging Face", "NVIDIA", "Baseten", "Cloudflare Workers AI", "Ollama", "Custom")
        val presets = JSONArray()
        names.forEach { presets.put(json("id" to it, "name" to it, "keySource" to "custom")) }
        presets.put(quotum)
        h.core.publish("models", noModel().put("presets", presets))
        val model = ModelsModel(h.scope).apply { follow() }
        val page = show(AddModelAccountPage(desktopContext(activity, h), model).view)
        // The solid menu draws into a picture; the glass one needs the GPU.
        surf.comma.android.ui.widget.LiquidGlass.enabled = false
        tap(page, activity.getString(R.string.ds_models_choose_provider))

        val menu = WindowInspector.getGlobalWindowViews().last { root -> all(root).any { it is ScrollContainer && it.isShown } && root !== activity.window.decorView }
        val scroll = all(menu).filterIsInstance<ScrollContainer>().single()
        scroll.fullScroll(View.FOCUS_DOWN)
        settle()
        val last = all(menu).first { it.contentDescription == "Quotum" }
        val viewport = Rect().also(scroll::getGlobalVisibleRect)
        val row = Rect().also(last::getGlobalVisibleRect)
        assertTrue("$row is not all inside $viewport", viewport.contains(row) && row.height() == last.height)

        val bitmap = Bitmap.createBitmap(page.rootView.width, page.rootView.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { drawColor(activity.getColor(R.color.token_bg_primary)) }
        activity.window.decorView.draw(canvas)
        val at = IntArray(2).also(menu::getLocationOnScreen)
        canvas.translate(at[0].toFloat(), at[1].toFloat())
        menu.draw(canvas)
        File("build/surfaces").apply { mkdirs() }.resolve("provider-menu-bottom.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        last.performClick()
        settle()
        assertEquals("https://api.quotum.org/v1", field(page, activity.getString(R.string.ds_models_endpoint)).text.toString())
    }

    @Test fun `a plugin the server has not set up says what is missing instead of connecting`() {
        fun missing(id: String, name: String, needs: String?) = json(
            "id" to id, "name" to name, "summary" to "Invented summary", "brand" to id, "installed" to false,
            "locked" to false, "activity" to "idle", "serverSetup" to "missing",
        ).apply { needs?.let { put("serverSetupNeeds", it) } }
        h.core.publish("plugins", json(
            "status" to "ready", "workspace" to "wsp_test",
            "plugins" to JSONArray().put(missing("github", "GitHub", "oauth_app")).put(missing("dropbox", "Dropbox", "composio"))
                // An older server does not say what it lacks.
                .put(missing("google", "Google Workspace", null)),
        ))
        val model = PluginsModel(h.scope).also { it.follow() }
        val context = desktopContext(activity, h)
        val list = show(PluginsPage(context).view)
        val listed = texts(list)
        assertTrue(listed.toString(), listed.containsAll(listOf("Server OAuth app not configured",
            "Server Composio key not configured", "Not set up on this server")))
        shot(list, "plugins-not-configured")

        val detail = show(PluginDetailPage(context, model, "github").view)
        val shown = texts(detail)
        assertTrue(shown.toString(), activity.getString(R.string.ds_plugins_needs_oauth_app_detail) in shown)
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
