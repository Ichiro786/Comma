package surf.comma.android.chat.live

import android.app.KeyguardManager
import android.view.View
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import surf.comma.android.conversation.AgentRequest
import surf.comma.android.conversation.AgentRequestOutcome
import surf.comma.android.conversation.AgentRequestStatus
import surf.comma.android.platform.DeviceConfirmation

// Invented test data only.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RequestCardKindsTest {
    private class Host : AgentRequestCardHost {
        override val opened = HashSet<String>()
        val decided = mutableListOf<Pair<String, Boolean>>()
        var decision = AgentDecision.SENT
        val drafted = mutableListOf<String>()
        var reports = true
        var browsers = 0
        var hasBrowser = true

        override fun authorize(url: String) = Unit
        override fun decline(requestId: String, done: (Boolean) -> Unit) = done(true)
        override fun fill(request: AgentRequest, done: (Boolean) -> Unit) = done(true)
        override fun shareLocation(requestId: String, always: Boolean, done: (AgentLocationAnswer) -> Unit) = Unit
        override fun decide(request: AgentRequest, approved: Boolean, done: (AgentDecision) -> Unit) {
            decided += request.id to approved
            done(decision)
        }

        override fun createTask(request: AgentRequest, done: (Boolean) -> Unit) {
            drafted += request.taskDraft!!.prompt
            done(reports)
        }

        override fun openBrowser(): Boolean {
            browsers++
            return hasBrowser
        }
    }

    private val now = 1_000_000L
    private val ask = DeviceConfirmation.ask

    @After fun restorePrompt() {
        DeviceConfirmation.ask = ask
    }

    /** As the core words each kind. */
    private fun read(type: String, extra: String, id: String = "cap-1", status: String = "pending", outcome: String? = null) =
        AgentRequest.parse(JSONObject("""{"id":"$id","type":"$type","status":"$status","expiresAt":${now + 90_000}$extra}""")
            .apply { outcome?.let { put("outcome", it) } })

    private fun phone(status: String = "pending", outcome: String? = null) = read("computer_use_start",
        ""","phone":{"title":"Pixel 8","target":"android:ABC","deviceId":"dev"}""", status = status, outcome = outcome)!!

    private fun task() = read("task_create", ""","taskCreate":{"title":null,"prompt":"${"Fix the build. ".repeat(60)}"}""")!!

    private fun browser() = read("browser_control", ""","browser":{"agentId":"a","sessionId":"s","url":"https://shop.example/signin"}""")!!

    private fun unknown() = read("unknown", ""","requestType":"purchase"""")!!

    private fun withCard(host: Host = Host(), block: (AgentRequestCardView, Host, ComponentActivity) -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val card = AgentRequestCardView(activity.get()) { now }.apply { hostOf = { host } }
            block(card, host, activity.get())
        } finally {
            activity.pause().stop().destroy()
        }
    }

    private fun texts(view: View): List<String> = buildList {
        if (view.visibility != View.VISIBLE) return@buildList
        if (view is android.widget.TextView) add(view.text.toString())
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) addAll(texts(view.getChildAt(i)))
    }

    @Test fun `every kind reads from the core and comes back the same from the row`() {
        for (request in listOf(phone(), task(), browser(), unknown())) {
            assertEquals(request, AgentRequest.parse(request.json()))
        }
        // Control is handed back in the browser: the takeover has no deadline of its own.
        assertNull(browser().expiresAt)
    }

    @Test fun `a type the app does not know, or one it cannot read, still has a card`() {
        assertEquals("purchase", unknown().unknownType)
        assertEquals("wire_transfer", read("wire_transfer", "")!!.unknownType)
        assertEquals("plugin_install", read("plugin_install", "")!!.unknownType)
        assertEquals(AgentRequestStatus.PENDING, read("purchase", "", status = "held")!!.status)
        assertNull(AgentRequest.parse(JSONObject("""{"type":"purchase","status":"pending"}""")))
    }

    @Test fun `an unknown request says so and offers nothing to press`() = withCard { card, _, _ ->
        card.show(unknown())
        val shown = texts(card)
        assertEquals(listOf("A request from your agent",
            "This version of Comma cannot show this kind of request (purchase). Update Comma to answer it."), shown)
    }

    @Test fun `each kind's precomputed row height is the height its card measures`() = withCard { card, _, activity ->
        val layout = AgentRequestCardLayout(activity) { now }
        val width = 1000
        for (request in listOf(phone(), task(), browser(), unknown())) {
            card.show(request)
            card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            assertEquals(request.json().getString("type"), layout.openHeight(request, width), card.measuredHeight)
        }
    }

    @Test fun `allow and deny reach the host, and an unconfirmed allow says nothing was sent`() = withCard { card, host, _ ->
        card.show(phone())
        assertEquals("Allow", card.authorize.text)
        assertEquals("Deny", card.decline.text)
        host.decision = AgentDecision.NOT_CONFIRMED
        card.authorize.performClick()
        assertEquals("Not confirmed. Nothing was sent.", card.noteShown)
        host.decision = AgentDecision.SENT
        card.decline.performClick()
        assertEquals(listOf("cap-1" to true, "cap-1" to false), host.decided)
        assertNull(card.noteShown)
    }

    @Test fun `answers show as receipts`() = withCard { card, _, _ ->
        card.show(phone("completed", "allowed"))
        assertEquals("Allowed in this chat", card.receiptLine)
        card.show(phone("completed", "denied"))
        assertEquals("Denied", card.receiptLine)
        card.show(task().copy(status = AgentRequestStatus.COMPLETED, outcome = AgentRequestOutcome.CREATED))
        assertEquals("Task created", card.receiptLine)
        card.show(browser().copy(status = AgentRequestStatus.COMPLETED, outcome = AgentRequestOutcome.RETURNED))
        assertEquals("Control returned", card.receiptLine)
        card.show(unknown().copy(status = AgentRequestStatus.COMPLETED))
        assertEquals("Closed", card.receiptLine)
    }

    @Test fun `a task card opens the sheet on the draft and a browser card opens the browser`() = withCard { card, host, _ ->
        card.show(task())
        host.reports = false
        card.authorize.performClick()
        assertEquals(listOf(task().taskDraft!!.prompt), host.drafted)
        assertEquals("The agent was not told about the task. Press Create task to try again.", card.noteShown)

        card.show(browser().copy(id = "cap-2"))
        assertEquals("Open browser", card.authorize.text)
        assertEquals(View.GONE, card.decline.visibility)
        card.authorize.performClick()
        assertEquals(1, host.browsers)
        assertNull(card.noteShown)
        host.hasBrowser = false
        card.authorize.performClick()
        assertNotNull(card.noteShown)
    }

    @Test fun `a locked phone is asked before an approval, and a refused prompt confirms nothing`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val asked = mutableListOf<String>()
            var answer = false
            DeviceConfirmation.ask = { _, title, done -> asked += title; done(answer) }
            val keyguard = shadowOf(activity.get().getSystemService(KeyguardManager::class.java))
            val results = mutableListOf<Boolean>()

            keyguard.setIsDeviceSecure(true)
            DeviceConfirmation.confirm(activity.get(), "Allow") { results += it }
            answer = true
            DeviceConfirmation.confirm(activity.get(), "Allow") { results += it }
            // With no screen lock there is nothing to ask.
            keyguard.setIsDeviceSecure(false)
            DeviceConfirmation.confirm(activity.get(), "Allow") { results += it }

            assertEquals(listOf(false, true, true), results)
            assertEquals(2, asked.size)
        } finally {
            activity.pause().stop().destroy()
        }
    }
}
