package surf.comma.android.chat.live

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import surf.comma.android.R
import surf.comma.android.chat.model.ChatMessage
import surf.comma.android.chat.model.ChatRole
import surf.comma.android.chat.render.MessageLayoutPrecomputer
import surf.comma.android.conversation.AgentQuestion
import surf.comma.android.conversation.AgentRequest
import surf.comma.android.conversation.QuestionChoice
import surf.comma.android.conversation.QuestionState
import surf.comma.android.conversation.QuestionStatus
import surf.comma.android.miniapps.MiniAppCardValue
import surf.comma.android.miniapps.MiniAppChatRow
import surf.comma.android.settings.devices.DeviceSetupOffer
import surf.comma.android.settings.devices.DeviceSetupOfferCard
import surf.comma.android.tasks.ui.TaskListCardView
import surf.comma.android.tasks.ui.TaskRefCardView
import surf.comma.android.ui.kit.dp
import java.io.File

/**
 * Every card the agent puts in the chat stands on one surface. The pictures go to app/build/surfaces/chat-cards-*.png.
 * Invented data only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-night-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentCardsLookTest {
    private val now = 1_800_000_000_000L
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).apply { get().setTheme(R.style.Theme_Chat) }.setup().get()

    private class Requests : AgentRequestCardHost {
        override val opened = HashSet<String>()
        override fun authorize(url: String) = Unit
        override fun decline(requestId: String, done: (Boolean) -> Unit) = done(false)
        override fun fill(request: AgentRequest, done: (Boolean) -> Unit) = done(true)
        override fun shareLocation(requestId: String, always: Boolean, done: (AgentLocationAnswer) -> Unit) = Unit
    }

    private class Questions : QuestionCardHost {
        override val forms = QuestionForms()
        override fun answer(questionMessageId: String, answer: QuestionCardAnswer, done: (Boolean) -> Unit) = done(true)
        override fun pickImages(questionMessageId: String, remaining: Int) = Unit
        override fun addImages(questionMessageId: String, uris: List<android.net.Uri>) = Unit
        override fun removeImage(questionMessageId: String, attachmentId: String) = Unit
        override fun retryImage(questionMessageId: String, attachmentId: String) = Unit
    }

    private fun request(json: String, act: (AgentRequestCardView) -> Unit = {}) = AgentRequestCardView(activity) { now }.apply {
        val host = Requests()
        hostOf = { host }
        show(AgentRequest.parse(JSONObject(json)))
        act(this)
    }

    private fun open(type: String, extra: String) = """{"id":"r-$type","type":"$type","status":"pending","expiresAt":${now + 900_000},$extra}"""

    private fun question(state: QuestionState) = QuestionCardView(activity).apply {
        val host = Questions()
        hostOf = { host }
        show(QuestionCardPayload(AgentQuestion("q", "Which draft goes to the printer?", listOf(
            QuestionChoice("a", "The short one", "Two pages, no photos", recommended = true),
            QuestionChoice("b", "The long one", "Six pages with the photos")), multiSelect = false, allowOther = true, state = state)))
    }

    private fun prepared(kind: String, payload: String) = kotlinx.coroutines.runBlocking {
        MessageLayoutPrecomputer(bubbles = true).prepare(listOf(ChatMessage(id = 1, conversationId = "c", role = ChatRole.AGENT, text = "",
            createdAt = 0, cardKind = kind, cardPayload = payload)), activity.resources.displayMetrics.widthPixels,
            activity.resources.displayMetrics.density, 1f, false).single()
    }

    /** Each card with the space it leaves at its side. */
    private fun cards(): List<Triple<String, View, Int>> = listOf(
        Triple("question", question(QuestionState(QuestionStatus.OPEN)), -1),
        Triple("question answered", question(QuestionState(QuestionStatus.ANSWERED, listOf("a"))), -1),
        Triple("sign in", request(open("oauth_authorization", """"oauth":{"provider":"github","reason":"To open the pull request you asked for.","authorizationUrl":"https://github.com/login"}""")), -1),
        Triple("sign in failed", request(open("oauth_authorization", """"oauth":{"provider":"github","reason":"To open the pull request you asked for.","authorizationUrl":"https://github.com/login"}""")) { it.decline.performClick() }, -1),
        Triple("phone", request(open("computer_use_start", """"phone":{"title":"Pixel 8","target":"android:A","deviceId":"d"}""")), -1),
        Triple("new task", request(open("task_create", """"taskCreate":{"title":"Print the flyers","prompt":"Send the short draft to the printer and ask for 200 copies."}""")), -1),
        Triple("browser", request(open("browser_control", """"browser":{"agentId":"a","sessionId":"s","url":"https://shop.example/signin"}""")), -1),
        Triple("unknown", request(open("unknown", """"requestType":"purchase"""")), -1),
        Triple("sign in done", request("""{"id":"r9","type":"oauth_authorization","status":"completed","outcome":"connected","oauth":{"provider":"github","reason":"x","account":"mira"}}"""), -1),
        Triple("task", TaskRefCardView(activity).apply { bindPlaceholder("t1", "Print the flyers") }, 72),
        Triple("tasks", TaskListCardView(activity).apply { bind(listOf(
            LiveRowKinds.TaskRef("t1", "Print the flyers", "in_progress", false), LiveRowKinds.TaskRef("t2", "Book the hall", "done", false),
            LiveRowKinds.TaskRef("t3", "Write to the band", "needs_review", false)), known = null) }, -1),
        Triple("mini app", MiniAppChatRow(activity).apply { bind(prepared(LiveRowKinds.MINI_APP,
            MiniAppCardValue("app", 3, "Seat planner", "Who sits where, by table", "c").json().toString())) }, -1),
        Triple("device", DeviceSetupOfferCard(activity).apply { localReporter = { "me" }
            bind(prepared(DeviceSetupOffer.TYPE, DeviceSetupOffer("o", "Kitchen speaker", "Comma One", "A1B2", "me", "open",
                System.currentTimeMillis() + 600_000, 1).json().toString())) }, -1),
    )

    private fun shoot(name: String) {
        val cards = cards()
        val width = activity.resources.displayMetrics.widthPixels - activity.dp(32)
        val page = LinearLayout(activity).apply { setBackgroundColor(activity.getColor(R.color.token_bg_primary)) }
        cards.chunked(5).forEach { part ->
            page.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                part.forEach { (_, view, high) -> addView(view, LinearLayout.LayoutParams(-1, if (high > 0) activity.dp(high) else -2).apply { topMargin = 48 }) }
            }, LinearLayout.LayoutParams(width, -2).apply { marginStart = 48 })
        }
        page.measure(View.MeasureSpec.makeMeasureSpec((width + 48) * page.childCount + 48, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bitmap))
        File("build/surfaces/chat-cards-$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // One fill under all of them, read where no card has words: a little in from its left edge, near its foot.
        val fill = Integer.toHexString(activity.getColor(R.color.token_bg_secondary))
        val seen = cards.associate { (what, view, _) ->
            val column = view.parent as View
            what to Integer.toHexString(bitmap.getPixel(column.left + view.left + activity.dp(5) + inset(view), view.bottom - view.height / 3))
        }
        assertEquals(cards.associate { it.first to fill }, seen)
    }

    /** A row with its own margins has its card inside them. */
    private fun inset(view: View): Int = if (view is MiniAppChatRow || view is DeviceSetupOfferCard) (view as android.view.ViewGroup).getChildAt(0).left else 0

    @Test fun `every card stands on the same surface, dark`() = shoot("dark")

    @Test @Config(qualifiers = "en-w411dp-h891dp-notnight-xxhdpi") fun `every card stands on the same surface, light`() = shoot("light")
}
