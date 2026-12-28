package surf.comma.android.dynamicui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import surf.comma.android.R
import surf.comma.android.chat.live.LiveRowKinds
import surf.comma.android.chat.model.ChatMessage
import surf.comma.android.chat.model.ChatRole
import surf.comma.android.chat.render.MessageLayoutPrecomputer
import surf.comma.android.chat.render.PreparedChatMessage
import surf.comma.android.core.CoreApi
import surf.comma.android.core.TopicValue
import java.io.File
import java.time.Duration

/** A declarative widget in its chat row: what the person sees, what their hand changes, and what that is kept as. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-night-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DynamicUiLiveCardTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).apply { get().setTheme(R.style.Theme_Chat) }.setup().get()
    private val proposed = ArrayList<String>()
    private val links = ArrayList<String>()
    private val opened = ArrayList<DynamicUiTarget>()
    private val saves = ArrayList<JSONObject>()
    private var saved: JSONObject? = null
    private lateinit var ui: JSONObject

    private val core = object : CoreApi {
        override suspend fun call(name: String, params: JSONObject): Any? = null.also { saves += JSONObject(params.toString()) }
        @Suppress("UNCHECKED_CAST")
        override fun <T> subscribe(topic: JSONObject, read: (Any?) -> T): Flow<TopicValue<T>> = when (topic.getString("topic")) {
            "dynamicUiState" -> flowOf(TopicValue.Value(read(saved)))
            else -> flowOf(TopicValue.Value(read(JSONObject().put("status", "ready").put("ui", ui))))
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private fun cards(proposes: Boolean = true) = DynamicUiCards(scope, { DynamicUiModel(core, it, "grp", it.id, { true }, scope) }, object : DynamicUiCards.Page {
        override fun open(target: DynamicUiTarget) { opened += target }
        override fun propose(text: String) { proposed += text }
        override val proposes = proposes
        override fun confirm(link: String) { links += link }
        override fun actions(item: PreparedChatMessage) = listOf("Reply" to { proposed += "reply" })
    })

    private fun prepared(content: String): PreparedChatMessage = runBlocking {
        MessageLayoutPrecomputer(cardHeights = DynamicUiCardLayout(activity), bubbles = true).prepare(listOf(ChatMessage(
            id = 1, conversationId = "c", role = ChatRole.AGENT, text = "Its summary", createdAt = 0,
            cardKind = LiveRowKinds.INTERACTIVE_SUMMARY, cardPayload = DynamicUiTarget(content, "c", "m", 0, "Its summary").json().toString())),
            activity.resources.displayMetrics.widthPixels, activity.resources.displayMetrics.density, 1f, false).single()
    }

    private fun row(view: String, state: String = "{}", version: Int = 4, content: String = "c1", host: DynamicUiCards = cards()): DynamicUiChatRow {
        ui = JSONObject().put("version", version).put("view", JSONObject(view)).put("state", JSONObject(state)).put("summary", "Its summary")
        val row = DynamicUiChatRow(activity)
        row.hostOf = { host }
        activity.setContentView(FrameLayout(activity).apply {
            setBackgroundColor(activity.getColor(R.color.token_bg_primary))
            addView(row, FrameLayout.LayoutParams(-1, -2))
        })
        row.bind(prepared(content))
        settle()
        return row
    }

    private fun settle(ms: Long = 1500) = shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(ms))

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).all() } }.orEmpty())
    private fun View.seen(): List<View> = if (visibility != View.VISIBLE) emptyList() else listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).seen() } }.orEmpty())
    private fun View.words() = seen().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun View.press(words: String) {
        var at: View? = seen().filterIsInstance<TextView>().first { it.text.toString() == words || it.contentDescription == words }
        while (at != null && !at.hasOnClickListeners()) at = at.parent as? View
        at!!.performClick()
        settle(50)
    }

    @Test fun `a press changes the card in place, and the last state is saved once`() {
        val row = row("""{"type":"surface","title":"Bagels","children":[
            {"type":"stepper","label":"Servings","bind":"n","min":1,"max":9},
            {"type":"text","text":"{n * 75} g of flour"},
            {"type":"text","text":"A big batch","when":"big"},
            {"type":"toggle","label":"Big","bind":"big"}]}""", """{"n":2}""")
        val before = row.all()
        assertEquals(listOf("Bagels", "Servings", "−", "2", "+", "150 g of flour", "Big"), row.words())
        row.press("+")
        row.press("+")
        row.press("Big")
        assertEquals(listOf("Bagels", "Servings", "−", "4", "+", "300 g of flour", "A big batch", "Big"), row.words())
        row.all().zip(before).forEach { (now, then) -> assertSame(then, now) }
        settle()
        assertEquals(1, saves.size)
        assertEquals("""{"n":4,"big":true}""", JSONObject(saves.single().getString("text")).let { """{"n":${it.getInt("n")},"big":${it.getBoolean("big")}}""" })
    }

    @Test fun `what the person left it at comes back`() {
        saved = JSONObject().put("state", """{"n":7}""")
        assertTrue("7 cups" in row("""{"type":"text","text":"{n} cups"}""", """{"n":2}""").words())
    }

    @Test fun `a widget proposes words and links, and does neither itself`() {
        val row = row("""{"type":"stack","children":[{"type":"button","label":"Order","variant":"primary","action":{"request":"Order {n} bagels"}},
            {"type":"link","label":"Recipe","href":"https://example.com/bagels"},{"type":"link","label":"Trap","href":"http://example.com"}]}""", """{"n":6}""")
        row.press("Order")
        assertEquals(listOf("Order 6 bagels"), proposed)
        row.press("Recipe")
        assertEquals(listOf("https://example.com/bagels"), links)
        assertFalse(row.seen().filterIsInstance<TextView>().first { it.text.toString() == "Trap" }.let { (it.parent.parent as View).hasOnClickListeners() })
        assertTrue(saves.isEmpty())
    }

    @Test fun `where nothing can be sent, a button that would propose is off`() {
        val row = row("""{"type":"button","label":"Order","action":{"request":"Order"}}""", host = cards(proposes = false))
        assertFalse(row.seen().first { (it as? TextView)?.text.toString() == "Order" }.isEnabled)
    }

    @Test fun `a part this app does not know says so, and a newer widget keeps its summary and its sheet`() {
        val part = row("""{"type":"stack","children":[{"type":"text","text":"Before"},{"type":"hologram","label":"The room"}]}""")
        assertEquals(listOf("Before", "The room\n" + activity.getString(R.string.widget_part_newer)), part.words())
        val newer = row("""{"type":"text","text":"New"}""", version = 5, content = "c2")
        assertEquals(listOf("Its summary"), newer.words())
        newer.press("Its summary")
        assertEquals(listOf("c2"), opened.map { it.id })
    }

    @Test fun `a tall card keeps its foot back until it is asked for`() {
        val row = row("""{"type":"stack","children":[${(1..40).joinToString { """{"type":"text","text":"Line $it"}""" }}]}""")
        val folded = row.height
        row.press(activity.getString(R.string.widget_show_all))
        settle()
        assertTrue("$folded then ${row.height}", row.height > folded * 1.5)
        row.press(activity.getString(R.string.widget_show_less))
        settle()
        assertEquals(folded, row.height)
    }

    @Test fun `a hold opens the card's menu and presses nothing under it`() {
        val row = row("""{"type":"button","label":"Order","action":{"request":"Order"}}""")
        val button = row.seen().first { (it as? TextView)?.text.toString() == "Order" }
        val at = IntArray(2).also(button::getLocationInWindow)
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int) = activity.window.decorView.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0] + 20f, at[1] + 20f, 0))
        touch(MotionEvent.ACTION_DOWN)
        settle(700)
        touch(MotionEvent.ACTION_UP)
        settle()
        assertTrue(proposed.isEmpty())
        activity.window.decorView.press("Reply")
        settle()
        assertEquals(listOf("reply"), proposed)
    }

    @Test fun `a slider sets its value by its steps`() {
        val row = row("""{"type":"stack","children":[{"type":"slider","label":"Heat","bind":"t","min":100,"max":250,"step":10,"unit":"°"}]}""", """{"t":180}""")
        val bar = row.all().filterIsInstance<SeekBar>().single()
        assertEquals(8, bar.progress)
        assertTrue("180°" in row.words())
        assertNotNull(bar.stateDescription)
        assertNull(saves.firstOrNull())
    }

    /** Pictures of the kinds of card, in both looks, for the eye: app/build/surfaces/agent-card-*.png. */
    private fun shoot(name: String) {
        val cards = SAMPLES.mapIndexed { i, (view, state) -> row(view, state, content = "s$i").also { (it.parent as ViewGroup).removeView(it) } }
        val columns = LinearLayout(activity).apply { setBackgroundColor(activity.getColor(R.color.token_bg_primary)) }
        val width = activity.resources.displayMetrics.widthPixels
        cards.chunked(3).forEach { part ->
            columns.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                part.forEach { addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 36 }) }
            }, LinearLayout.LayoutParams(width, -2))
        }
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(columns, FrameLayout.LayoutParams(width * 3, -2)) })
        settle()
        columns.measure(View.MeasureSpec.makeMeasureSpec(width * columns.childCount, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        columns.layout(0, 0, columns.measuredWidth, columns.measuredHeight)
        val bitmap = Bitmap.createBitmap(columns.width, columns.height, Bitmap.Config.ARGB_8888)
        columns.draw(Canvas(bitmap))
        val file = File("build/surfaces/agent-card-$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(cards.all { it.height > 200 })
    }

    @Test fun `draws every kind of card, dark`() = shoot("dark")

    @Test @Config(qualifiers = "en-w411dp-h891dp-notnight-xxhdpi") fun `draws every kind of card, light`() = shoot("light")

    private companion object {
        val SAMPLES = listOf(
            // Information.
            """{"type":"surface","title":"Kyoto, this weekend","subtitle":"Dry, cool mornings","badge":"Good","tone":"success","source":"JMA","observedAt":"2026-11-20T08:30:00Z","children":[
                {"type":"grid","cols":3,"children":[{"type":"metric","label":"Saturday","value":"17","unit":"°C","delta":{"value":"2°","direction":"up"}},
                {"type":"metric","label":"Sunday","value":"15","unit":"°C","delta":{"value":"4°","direction":"down","good":false}},{"type":"metric","label":"Rain","value":"5","unit":"%"}]},
                {"type":"chart","chart":"line","title":"Hour by hour","unit":"°","labels":["6","9","12","15","18","21"],"series":[{"name":"Sat","values":[8,12,16,17,14,11]},{"name":"Sun","values":[6,9,13,15,12,9]}]}]}""" to "{}",
            // A form.
            """{"type":"surface","title":"Bagels","subtitle":"Scales the recipe","children":[{"type":"stepper","label":"Servings","bind":"n","min":1,"max":24},
                {"type":"slider","label":"Oven","bind":"t","min":180,"max":250,"step":5,"unit":"°C"},{"type":"segmented","label":"Flour","bind":"flour","options":[{"value":"w","label":"White"},{"value":"s","label":"Spelt"},{"value":"r","label":"Rye"}]},
                {"type":"toggle","label":"Overnight rise","note":"In the fridge","bind":"cold"},{"type":"toggle","style":"check","label":"Scale is out","bind":"scale"},
                {"type":"divider"},{"type":"kv","items":[{"label":"Flour","value":"{n * 75} g"},{"label":"Water","value":"{round(n * 41)} g"}]},
                {"type":"row","justify":"end","children":[{"type":"button","label":"Reset","action":{"set":{"n":6}}},{"type":"button","label":"Use this","variant":"primary","action":{"request":"x"}}]}]}""" to """{"n":8,"t":220,"flour":"s","cold":true,"scale":true}""",
            // Progress.
            """{"type":"surface","title":"Moving your photos","subtitle":"3 of 4 albums","tone":"brand","badge":"Running","children":[{"type":"progress","label":"2,140 of 3,002","value":71,"tone":"brand"},
                {"type":"collapse","title":"What is left","open":true,"body":[{"type":"table","columns":["Album","Photos","Size"],"rows":[["Lisbon",412,"1.9 GB"],["Family",450,"2.4 GB"]]}]}]}""" to "{}",
            // A choice.
            """{"type":"surface","title":"Two flights fit","children":[{"type":"tabs","items":[{"id":"a","label":"Morning","body":[{"type":"kv","items":[{"label":"Leaves","value":"08:10"},{"label":"Arrives","value":"11:45"},{"label":"Price","value":"€184","badge":"Lowest","tone":"success"}]}]},
                {"id":"b","label":"Evening","body":[{"type":"text","text":"x"}]}]},{"type":"range_bar","label":"Your day","min":6,"max":24,"ranges":[{"label":"Flight","start":8,"end":12,"tone":"brand"},{"label":"Meeting","start":14,"end":15.5,"tone":"warning"}],"ticks":["6","12","18","24"]},
                {"type":"button","label":"Take the morning flight","variant":"primary","action":{"request":"x"}}]}""" to "{}",
            // A receipt.
            """{"type":"surface","title":"Paid","badge":"Done","tone":"success","meta":"14:02","children":[{"type":"kv","items":[{"label":"To","value":"Blue Bottle"},{"label":"Amount","value":"$18.40"},{"label":"Reference","value":"BB-2291","mono":true}]},{"type":"link","label":"Receipt","detail":"bluebottle.example","href":"https://example.com"}]}""" to "{}",
            // A failure.
            """{"type":"surface","title":"Couldn’t book the table","badge":"Failed","tone":"error","children":[{"type":"text","text":"The restaurant is full at **19:30**. There is room at 18:00 and 21:15.","muted":true},
                {"type":"row","children":[{"type":"button","label":"Try 18:00","variant":"primary","action":{"request":"x"}},{"type":"button","label":"Try 21:15","action":{"request":"x"}},{"type":"button","label":"Drop it","variant":"ghost","action":{"request":"x"}}]}]}""" to "{}",
            // A drawing, a comparison and a part from the future.
            """{"type":"surface","title":"Sofa in the corner","children":[{"type":"svg","ariaLabel":"Room plan","viewBox":"0 0 200 90","shapes":[{"type":"rect","x":4,"y":4,"width":192,"height":82,"rx":6,"tone":"muted"},{"type":"rect","x":12,"y":12,"width":70,"height":26,"rx":5,"fill":true,"tone":"brand"},{"type":"path","d":"M120 70 Q150 30 184 62","dash":true},{"type":"text","x":47,"y":29,"text":"sofa","anchor":"middle"}]},
                {"type":"diff","title":"Note to the movers","segments":[{"kind":"same","text":"Bring it in through the "},{"kind":"del","text":"front"},{"kind":"add","text":"garden"},{"kind":"same","text":" door."}]},
                {"type":"surface","title":"Fits","subtitle":"12 cm to spare","children":[{"type":"chart","chart":"bar","labels":["Wall","Sofa","Door"],"values":[240,228,90]}]},{"type":"hologram","label":"Walk through"}]}""" to "{}",
        )
    }
}
