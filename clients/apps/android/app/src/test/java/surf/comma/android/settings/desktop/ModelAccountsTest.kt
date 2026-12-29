package surf.comma.android.settings.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import surf.comma.android.core.CoreError
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-night-420dpi")
class ModelAccountsTest {
    private val h = DesktopHarness()
    private lateinit var activity: ComponentActivity
    private lateinit var controller: org.robolectric.android.controller.ActivityController<ComponentActivity>
    private val soon = Instant.now().plusSeconds(3_600).toString()

    @Before fun start() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Chat)
        activity = controller.setup().get()
    }

    @After fun stop() = controller.pause().stop().destroy().let { }

    private fun plan(id: String, name: String, percent: Int, source: String = "codex", status: String = "active") = json("id" to id, "source" to source,
        "name" to name, "status" to status, "version" to "v1", "disabled" to false, "subscription" to true,
        "meters" to JSONArray().put(json("window" to "5h", "percent" to percent, "resetAt" to soon)))

    private fun models(profiles: List<JSONObject>, router: JSONObject = json("kind" to "builtin")) = json(
        "workspace" to "wsp_test", "error" to false,
        "catalog" to json("sources" to json("codex" to json("name" to "ChatGPT"), "claude" to json("name" to "Claude"))),
        "presets" to JSONArray().put(json("id" to "openai", "keySource" to "openai", "subscriptionSource" to "codex")),
        "profiles" to JSONArray(profiles),
        "models" to JSONArray()
            .put(json("id" to "claude-opus", "name" to "Opus", "vendor" to "Anthropic", "efforts" to JSONArray(listOf("low", "high")), "serving" to JSONArray(listOf("c1"))))
            .put(json("id" to "gpt-5", "name" to "GPT-5", "vendor" to "OpenAI", "efforts" to JSONArray(listOf("low", "high")),
                "serving" to JSONArray(profiles.map { it.getString("id") }))),
        "agents" to json("agents" to json("router" to json("agent_id" to "agt_1", "selection" to router)), "task_model" to json("selection" to json("kind" to "builtin"))))

    private fun texts(view: View): List<String> = buildList {
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && v.text.isNotEmpty()) add(v.text.toString())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
    }

    private fun tap(root: View, text: String) {
        fun find(v: View): View? = when {
            v.visibility != View.VISIBLE -> null
            v is TextView && v !is EditText && v.text.toString() == text -> v
            v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        var view: View? = find(root) ?: error("no $text in ${texts(root)}")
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

    @Test fun `each account says whether it can serve, and what is left`() {
        h.core.publish("models", models(listOf(plan("a", "Work", 62), plan("b", "Home", 0), plan("c1", "Claude", 80, "claude", "login"),
            // The server calls a healthy account either word.
            plan("d", "Spare", 40, status = "connected"))))
        val page = show(ModelsPage(desktopContext(activity, h)).view)
        val shown = texts(page)
        assertTrue(shown.toString(), shown.containsAll(listOf("Work", "62% remaining", "Home", "Out of quota", "Claude", "Sign in again", "40% remaining")))
        shot(page, "models-page")
    }

    private fun gemini(id: String, name: String) = json("id" to id, "source" to "google", "name" to name, "key_hint" to "…$id", "status" to "ok",
        "version" to "v1", "disabled" to false, "subscription" to false)

    private fun google(vararg profiles: JSONObject, task: JSONObject = json("kind" to "builtin")): JSONObject = models(profiles.toList()).apply {
        getJSONObject("catalog").getJSONObject("sources").put("google", json("name" to "Google"))
        getJSONArray("presets").put(json("id" to "google", "keySource" to "google"))
        getJSONArray("models").put(json("id" to "gemini-pro", "name" to "Gemini Pro", "vendor" to "Google", "serving" to JSONArray(profiles.map { it.getString("id") })))
        getJSONObject("agents").put("task_model", json("selection" to task))
    }

    @Test fun `several Gemini accounts stand together, and one more goes in by key and name`() {
        h.core.publish("models", google(gemini("g1", "Personal"), gemini("g2", "Work"), task = json("kind" to "catalog", "model" to "gemini-pro", "profile_id" to "g2")))
        h.core.publish("stations", json("stations" to JSONArray()
            .put(json("id" to "st1", "name" to "Studio", "link" to json("state" to "online")))
            .put(json("id" to "st2", "name" to "Laptop", "link" to json("state" to "online")))
            .put(json("id" to "st3", "name" to "Old PC", "link" to json("state" to "offline")))))
        h.core.on("stations.profiles") {
            if (it.getString("station") == "st1") JSONArray().put(json("id" to "p", "name" to "Antigravity", "runtimes" to JSONArray(listOf("agy")), "models" to JSONArray(listOf("a", "b"))))
            else JSONArray().put(json("id" to "q", "name" to "Codex", "runtimes" to JSONArray(listOf("codex"))))
        }
        val opened = mutableListOf<surf.comma.android.settings.SettingsPage>()
        val context = object : surf.comma.android.settings.SettingsContext by desktopContext(activity, h) {
            override fun open(page: surf.comma.android.settings.SettingsPage) { opened += page }
        }
        val model = ModelsModel(h.scope).apply { follow() }
        val page = show(GooglePage(context, model).view)
        val shown = texts(page)
        assertTrue(shown.toString(), shown.containsAll(listOf("Personal", "Work", "New tasks", "Studio", "Ready", "Antigravity · 2 models\na, b", "Laptop", "Not set up", "Old PC", "Offline")))
        assertEquals("only computers that answer are asked", setOf("st1", "st2"), h.core.called("stations.profiles").map { it.getString("station") }.toSet())
        // Presence that changes does not ask them all again.
        h.core.publish("stations", json("stations" to JSONArray().put(json("id" to "st1", "name" to "Studio", "link" to json("state" to "online")))))
        settle()
        assertEquals(2, h.core.called("stations.profiles").size)
        shot(page, "google-page")

        tap(page, "Add Gemini account")
        val form = show(opened.last().view)
        fun fields(v: View): List<EditText> = if (v is EditText) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { fields(v.getChildAt(it)) } else emptyList()
        val (name, key) = fields(form).filter { it.isShown }
        name.setText("Third")
        key.setText("test-key")
        tap(form, "Connect account")
        val sent = h.core.called("models.createProfile").single()
        assertEquals("google", sent.getString("source"))
        assertEquals("Third", sent.getString("name"))
        assertEquals("the key leaves the form", "", key.text.toString())
    }

    @Test fun `with no computer and no key the page says how to add one and hands over the command`() {
        h.core.publish("models", google())
        h.core.publish("stations", json("stations" to JSONArray()))
        val expires = Instant.now().plusSeconds(3_600)
        h.core.on("devices.enroll") {
            json("command" to "curl -fsSL https://comma.example/stations/install.sh | sh -s -- one-time", "expiresAt" to expires.epochSecond)
        }
        val opened = mutableListOf<surf.comma.android.settings.SettingsPage>()
        val context = object : surf.comma.android.settings.SettingsContext by desktopContext(activity, h) {
            override fun open(page: surf.comma.android.settings.SettingsPage) { opened += page }
        }
        val model = ModelsModel(h.scope).apply { follow() }
        val page = show(GooglePage(context, model).view)
        val shown = texts(page)
        assertTrue(shown.toString(), shown.containsAll(listOf("No connected computers", "Get the command to add a computer", "Antigravity CLI help")))
        assertTrue(shown.toString(), shown.any { it.contains("Linux computer") && it.contains("sign in with agy") })
        assertFalse("nothing is asked for before the person asks", h.core.called("devices.enroll").isNotEmpty())

        tap(page, "Get the command to add a computer")
        assertEquals("wsp_test", h.core.called("devices.enroll").single().getString("workspace"))
        val with = texts(page)
        val command = "curl -fsSL https://comma.example/stations/install.sh | sh -s -- one-time"
        assertTrue(with.toString(), command in with)
        val until = android.text.format.DateFormat.getTimeFormat(activity).format(java.util.Date(expires.epochSecond * 1000))
        assertTrue(with.toString(), "It works once, until $until." in with)
        tap(page, "Copy command")
        val clip = activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals(command, clip.getItemAt(0).text.toString())
        shot(page, "google-empty")

        // With no key yet, a Gemini account can still be added from here.
        tap(page, "Add Gemini account")
        assertEquals(1, opened.size)
    }

    @Test fun `each computer shows its own account, and one without can be set up`() {
        h.core.publish("models", google())
        h.core.publish("stations", json("stations" to JSONArray()
            .put(json("id" to "st1", "name" to "Studio", "link" to json("state" to "online")))
            .put(json("id" to "st2", "name" to "Cloud box", "link" to json("state" to "online")))))
        fun agy(account: String) = JSONArray().put(json("id" to "machine-agy", "name" to account,
            "runtimes" to JSONArray(listOf("agy")), "models" to JSONArray(listOf("Gemini 3 Pro"))))
        var signedIn = false
        var chosen = false
        h.core.on("stations.profiles") {
            when {
                it.getString("station") == "st1" -> agy("ada@example.com")
                chosen -> agy("grace@example.com")
                else -> JSONArray()
            }
        }
        h.core.on("stations.useOwnLogin") {
            if (!signedIn) throw CoreError("http_400", "Antigravity CLI is not signed in here.")
            chosen = true
            null
        }
        val model = ModelsModel(h.scope).apply { follow() }
        val page = show(GooglePage(desktopContext(activity, h), model).view)
        val shown = texts(page)
        assertTrue(shown.toString(), "ada@example.com · 1 model\nGemini 3 Pro" in shown)
        assertTrue(shown.toString(), shown.containsAll(listOf("Studio", "Cloud box", "Not set up", "Add another computer")))

        tap(page, "Use this computer’s sign-in")
        assertTrue(texts(page).toString(), "Antigravity CLI is not signed in here." in texts(page))

        signedIn = true
        tap(page, "Use this computer’s sign-in")
        val after = texts(page)
        assertTrue(after.toString(), "grace@example.com · 1 model\nGemini 3 Pro" in after)
        assertTrue(after.toString(), "ada@example.com · 1 model\nGemini 3 Pro" in after)
        assertFalse(after.toString(), "Use this computer’s sign-in" in after)
        assertEquals(listOf("st2" to "agy", "st2" to "agy"),
            h.core.called("stations.useOwnLogin").map { it.getString("station") to it.getString("runtime") })
    }

    @Test fun `an account is put to use from its own page`() {
        h.core.publish("models", google(gemini("g1", "Personal"), gemini("g2", "Work")))
        val model = ModelsModel(h.scope).apply { follow() }
        val page = show(ModelAccountPage(desktopContext(activity, h), model, "g1").view)
        shot(page, "google-account")
        tap(page, "Main chat")
        tap(activity.window.decorView, "Gemini Pro")
        val sent = h.core.called("models.setAgentModel").single().getJSONObject("selection")
        assertEquals("g1", sent.getString("profile_id"))
        assertEquals("gemini-pro", sent.getString("model"))
        assertTrue("a paid account was chosen by name", sent.getBoolean("allow_paid"))
    }

    @Test fun `an account that ran out is replaced only when the person says so`() {
        h.core.publish("models", models(listOf(plan("a", "Work", 0), plan("b", "Home", 30), plan("c", "Spare", 90)),
            json("kind" to "catalog", "model" to "gpt-5", "reasoning_effort" to "high", "profile_id" to "a")))
        val page = show(ModelsPage(desktopContext(activity, h)).view)
        assertTrue("Work cannot be used now. Switch to Spare?" in texts(page))
        assertTrue(h.core.called("models.setAgentModel").isEmpty())
        tap(page, "Use Spare · Main chat")
        val sent = h.core.called("models.setAgentModel").single().getJSONObject("selection")
        assertEquals("c", sent.getString("profile_id"))
        assertEquals("high", sent.getString("reasoning_effort"))
    }

    @Test fun `a paid key is not offered unless paid accounts are allowed`() {
        val key = json("id" to "k", "source" to "openai", "status" to "ok", "disabled" to false, "subscription" to false)
        val profiles = listOf(plan("a", "Work", 0), key)
        val chosen = ModelSelection("catalog", "gpt-5", profile = "a")
        assertNull(ModelAccounts.fallback(chosen, listOf("a", "k"), profiles))
        assertEquals("k", ModelAccounts.fallback(chosen.copy(allowPaid = true), listOf("a", "k"), profiles)?.getString("id"))
        assertNull(ModelAccounts.fallback(chosen.copy(profile = null, allowPaid = true), listOf("a", "k"), profiles))
    }

    @Test fun `a device sign-in goes on after the page and the app were closed`() {
        h.core.publish("models", models(emptyList()))
        h.core.on("models.signIn.begin") { json("id" to "try-1", "url" to "https://example.com/device", "expires_at" to soon,
            "mode" to "device", "user_code" to "ABCD-1234", "interval" to 5) }
        val answer = CompletableDeferred<Any?>()
        h.core.on("models.signIn.wait") { answer.await() }
        val model = ModelsModel(h.scope).apply { follow() }
        val page = AddModelAccountPage(desktopContext(activity, h), model, renewing = json("id" to "a", "version" to "v1", "source" to "codex"))
        show(page.view)
        tap(page.view, "Sign in with subscription")
        assertTrue("ABCD-1234" in texts(page.view))
        shot(page.view, "sign-in-device")
        page.onRemoved()

        // What a new process reads.
        val kept = PendingSignIns.of(activity).read(h.scope)!!
        var closed = false
        val context = object : surf.comma.android.settings.SettingsContext by desktopContext(activity, h) { override fun back() { closed = true } }
        val again = AddModelAccountPage(context, model, resuming = kept)
        show(again.view)
        assertTrue("ABCD-1234" in texts(again.view))
        val waited = h.core.called("models.signIn.wait").last()
        assertEquals("try-1", waited.getString("attempt"))
        assertEquals(soon, waited.getString("expires_at"))
        answer.complete(json("id" to "a"))
        settle()
        assertTrue(closed)
        assertNull(PendingSignIns.of(activity).read(h.scope))
    }

    @Test fun `a lost connection keeps the sign-in, a refusal ends it`() {
        h.core.publish("models", models(emptyList()))
        val signIns = PendingSignIns.of(activity)
        val pending = PendingSignIn("codex", json("id" to "try-2", "url" to "https://example.com/device", "expires_at" to soon,
            "mode" to "device", "user_code" to "WXYZ-0000"), null)
        signIns.write(h.scope, pending)
        var error: Exception = CoreError("network", "You are offline")
        h.core.on("models.signIn.wait") { throw error }
        val page = AddModelAccountPage(desktopContext(activity, h), ModelsModel(h.scope).apply { follow() }, resuming = pending)
        show(page.view)
        assertTrue(texts(page.view).any { "You are offline" in it })
        assertNotNull(signIns.read(h.scope))
        error = CoreError("authorization_expired", "expired")
        tap(page.view, "Check again")
        assertTrue("This sign-in expired. Start again." in texts(page.view))
        assertNull(signIns.read(h.scope))
    }

    @Test fun `a code copied from the browser finishes the sign-in`() {
        h.core.publish("models", models(emptyList()))
        val pending = PendingSignIn("claude", json("id" to "try-3", "url" to "https://example.com/oauth", "expires_at" to soon), null)
        val page = AddModelAccountPage(desktopContext(activity, h), ModelsModel(h.scope).apply { follow() }, resuming = pending)
        show(page.view)
        activity.getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("", " code-1#state-1\n"))
        tap(page.view, "Paste and finish")
        val sent = h.core.called("models.signIn.complete").single()
        assertEquals("try-3", sent.getString("attempt"))
        assertEquals("code-1#state-1", sent.getString("code"))
        shot(page.view, "sign-in-paste")
    }

    @Test fun `the chat's sheet changes the main chat's model at once and keeps favourites first`() {
        h.core.publish("models", models(listOf(plan("a", "Work", 62), plan("c1", "Claude", 80, "claude"))))
        val sheet = ModelSheet(activity, h.scope) {}
        sheet.show()
        settle()
        val root = activity.window.decorView
        val order = { texts(root).filter { it == "GPT-5" || it == "Opus" } }
        assertEquals(listOf("Opus", "GPT-5"), order())
        fun pin(v: View): View? = if (v.contentDescription == "Add GPT-5 to favourites") v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { pin(g.getChildAt(it)) } }
        pin(root)!!.performClick()
        settle()
        assertEquals(listOf("GPT-5", "Opus"), order())
        tap(root, "GPT-5")
        val sent = h.core.called("models.setAgentModel").single()
        assertEquals("agt_1", sent.getString("agent"))
        assertEquals("gpt-5", sent.getJSONObject("selection").getString("model"))
        h.core.publish("models", models(listOf(plan("a", "Work", 62), plan("c1", "Claude", 80, "claude")),
            json("kind" to "catalog", "model" to "gpt-5", "reasoning_effort" to "high")))
        settle()
        assertTrue(texts(root).contains("high"))
        shot(root, "model-sheet")
        assertFalse(texts(root).contains("No matching models"))
    }
}
