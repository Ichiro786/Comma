package surf.comma.android.dynamicui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import org.json.JSONObject
import surf.comma.android.R
import surf.comma.android.settings.SettingsSwitch
import surf.comma.android.settings.dp
import surf.comma.android.settings.roundRect
import surf.comma.android.settings.text
import surf.comma.android.ui.kit.pressedFill
import surf.comma.android.ui.kit.tactile
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceTick
import surf.comma.android.ui.widget.AgentCardSurface
import kotlin.math.roundToInt

/** What a widget on the page can ask for. It reaches nothing else: no tool, no message, no page of its own. */
internal interface ViewTreeHost {
    /** The widget's state changed under the person's hand. */
    fun changed(state: ViewState)
    /** Words the widget proposes; the person sends them. */
    fun propose(text: String)
    /** False on a page with nowhere to put them: what would propose is then not offered. */
    val proposes: Boolean
    fun open(link: String)
}

/**
 * A declarative widget ([ViewTree]) in the app's own views. The views are made once; a change of state only updates
 * them in place, so nothing flickers and a control keeps its touch while its value moves. A kind this app does not
 * know shows its children, or says that it needs a newer version: no part of a card is dropped without a word.
 */
@SuppressLint("ViewConstructor")
internal class ViewTreeView(context: Context, node: JSONObject, start: ViewState, private val host: ViewTreeHost) : FrameLayout(context) {
    private val updates = ArrayList<(ViewState) -> Unit>()
    private var updating = false
    private val ink = ViewTreeInk(context)
    var state: ViewState = start
        private set
    private val root: View

    init {
        // One frame around everything, unless the author's own surface is that frame.
        root = surface(if (node.opt("type") == "surface") node else JSONObject().put("type", "surface").put("children", org.json.JSONArray().put(node)))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        update()
    }

    /** The frame is as tall as it is given to be, so it can grow and close while what is on it keeps its shape. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) = root.layout(0, 0, right - left, bottom - top)

    /** Another place changed the widget's state: it is shown, and not sent back. */
    fun show(next: ViewState) {
        if (next == state) return
        state = next
        update()
    }

    private fun change(next: ViewState) {
        if (next == state) return
        state = next
        update()
        host.changed(next)
    }

    private fun update() {
        updating = true
        updates.forEach { it(state) }
        updating = false
    }

    private fun build(node: JSONObject): View {
        val view = when (node.opt("type")) {
            "stack" -> group(ViewTreeLayout(context, ViewTreeLayout.Kind.STACK, gap(node, "md"), node.words("align")), node)
            "row" -> group(ViewTreeLayout(context, ViewTreeLayout.Kind.ROW, gap(node, "md"), node.words("align"), node.words("justify"),
                wraps = node.opt("wrap") != false), node)
            "grid" -> grid(node)
            "surface" -> surface(node, nested = true)
            "divider" -> rule()
            "text" -> words(node)
            "metric" -> metric(node)
            "badge" -> badge(node.words("label").orEmpty(), node.words("tone"))
            "progress" -> progress(node)
            "kv" -> facts(node)
            "table" -> table(node)
            "chart" -> chart(node)
            "tabs" -> tabs(node)
            "collapse" -> collapse(node)
            "toggle" -> toggle(node)
            "slider" -> slider(node)
            "stepper" -> stepper(node)
            "segmented" -> segmented(node)
            "diff" -> diff(node)
            "range_bar" -> titled(node.words("label"), ViewTreeRanges(context, node))
            "svg" -> ViewTreeDrawing(context, node)
            "button" -> button(node)
            "link" -> link(node)
            else -> unknown(node)
        }
        node.words("when")?.let { condition -> updates += { state -> show(view, ViewTree.holds(condition, state)) } }
        return view
    }

    /** What a condition brings in fades in where it stands; what it takes away goes at once, as the card closes over it. */
    private fun show(view: View, on: Boolean) {
        if (view.isVisible == on) return
        view.isVisible = on
        view.animate().cancel()
        view.alpha = 1f
        if (on && isAttachedToWindow && isLaidOut) {
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(DesignMotion.durationMillis(DesignMotion.stateChange).toLong()).start()
        }
    }

    private fun gap(node: JSONObject, normal: String): Int = context.dp(when (node.words("gap") ?: normal) {
        "xs" -> 4
        "sm" -> 6
        "lg" -> 12
        else -> 8
    })

    private fun group(layout: ViewGroup, node: JSONObject): View = layout.also { fill(it, node.optJSONArray("children")) }

    private fun fill(layout: ViewGroup, nodes: org.json.JSONArray?) = nodes.nodes().forEach { child ->
        val own = child.opt("type") in OWN_SIZE
        layout.addView(build(child), ViewGroup.LayoutParams(if (own) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun column(gap: Int) = ViewTreeLayout(context, ViewTreeLayout.Kind.STACK, context.dp(gap), null)

    private fun grid(node: JSONObject): View {
        // Large text needs the width: four columns become two, and two become one.
        val asked = (node.finite("cols")?.toInt() ?: 2).coerceIn(1, 4)
        val scale = resources.configuration.fontScale
        val columns = when {
            scale >= LARGEST_TEXT -> 1
            scale >= LARGE_TEXT -> asked.coerceAtMost(2)
            else -> asked
        }
        return group(ViewTreeLayout(context, ViewTreeLayout.Kind.GRID, gap(node, "lg"), null, columns = columns, across = context.dp(if (columns > 2) 12 else 16)), node)
    }

    private fun surface(node: JSONObject, nested: Boolean = false): View = column(16).apply {
        val pad = context.dp(if (nested) 12 else 16)
        setPadding(pad, pad, pad, pad)
        // A surface on the card is a quieter panel of it, not a second card.
        if (nested) background = roundRect(ink.faint(0.05f), context.dp(14).toFloat())
        else AgentCardSurface.on(this, node.words("tone")?.takeIf { it in STATES }?.let(ink::of))
        val side = ViewTreeLayout(context, ViewTreeLayout.Kind.ROW, context.dp(6), "center", wraps = false)
        node.words("meta")?.let { side.addView(line(Level.MINI, R.color.token_text_tertiary, it)) }
        node.words("badge")?.let { side.addView(badge(it, node.words("tone"))) }
        val head = LinearLayout(context).apply {
            gravity = Gravity.TOP
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                node.words("title")?.let { addView(line(if (nested) Level.REGULAR else Level.LARGE, R.color.token_text_primary, it, DesignFonts.semibold).apply { ViewCompat.setAccessibilityHeading(this, true) }) }
                node.words("subtitle")?.let { addView(line(Level.SMALL, R.color.token_text_tertiary, it), LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(2) }) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (side.childCount > 0) addView(side, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(8); topMargin = context.dp(4) })
        }
        if (listOf("title", "subtitle", "meta", "badge").any { node.words(it) != null }) addView(head)
        fill(this, node.optJSONArray("children"))
        val seen = node.words("observedAt")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        if (node.words("source") != null || seen != null) addView(ViewTreeLayout(context, ViewTreeLayout.Kind.ROW, context.dp(8), "center", "between").apply {
            node.words("source")?.let { addView(line(Level.MINI, R.color.token_text_quaternary, it)) }
            seen?.let { addView(context.text(Level.MINI, R.color.token_text_quaternary).apply { text = moment(it) }) }
        })
    }

    private fun moment(at: Long) = android.text.format.DateUtils.formatDateTime(context, at, android.text.format.DateUtils.FORMAT_SHOW_DATE or
        android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_ALL)

    private fun rule() = View(context).apply {
        setBackgroundColor(ink.rule)
        minimumHeight = 1
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** One text that follows the state its template reads. */
    private fun line(level: Level, color: Int, template: String, weight: Int = DesignFonts.regular): TextView = context.text(level, color, weight).apply { follow(this, template) }

    private fun follow(view: TextView, template: String) {
        view.fontFeatureSettings = "tnum"
        if ('{' !in template && '}' !in template) view.text = template
        else updates += { state -> ViewTree.fill(template, state).let { if (view.text.toString() != it) view.text = it } }
    }

    private fun words(node: JSONObject): View {
        val role = node.words("role")
        val strong = role == "title" || role == "heading"
        val level = when (role) { "title" -> Level.LARGE; "caption" -> Level.MINI; "mono" -> Level.SMALL; else -> Level.REGULAR }
        val color = when {
            node.optBoolean("muted") || role == "caption" -> R.color.token_text_tertiary
            strong -> R.color.token_text_primary
            else -> R.color.token_text_secondary
        }
        return line(level, color, node.words("text").orEmpty(), if (strong || node.optBoolean("bold")) DesignFonts.semibold else DesignFonts.regular).apply {
            if (role == "mono") typeface = Typeface.MONOSPACE
            if (role == "title") ViewCompat.setAccessibilityHeading(this, true)
            tone(node.words("tone"))?.let(::setTextColor)
        }
    }

    private fun tone(name: String?): Int? = when (name) {
        "brand" -> ink.brand
        "success", "warning", "error" -> ink.of(name)
        else -> null
    }

    private fun badge(label: String, tone: String?): TextView = context.text(Level.MINI, R.color.token_text_secondary, DesignFonts.medium).apply {
        follow(this, label)
        val (back, front) = when (tone) {
            "brand" -> R.color.token_inbox_badge_brand_bg to R.color.token_inbox_badge_brand_fg
            "success" -> R.color.token_inbox_badge_success_bg to R.color.token_inbox_badge_success_fg
            "warning" -> R.color.token_inbox_badge_warning_bg to R.color.token_inbox_badge_warning_fg
            "error" -> R.color.token_inbox_badge_error_bg to R.color.token_inbox_badge_error_fg
            else -> R.color.token_bg_quaternary to R.color.token_text_secondary
        }
        setTextColor(context.getColor(front))
        background = roundRect(context.getColor(back), context.dp(99).toFloat())
        setPadding(context.dp(8), context.dp(2), context.dp(8), context.dp(2))
    }

    private fun metric(node: JSONObject): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isScreenReaderFocusable = true
        addView(line(Level.MINI, R.color.token_text_tertiary, node.words("label").orEmpty()))
        addView(LinearLayout(context).apply {
            isBaselineAligned = true
            addView(line(Level.TITLE2, R.color.token_text_primary, node.words("value").orEmpty(), DesignFonts.semibold).apply {
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(14, (textSize / resources.displayMetrics.scaledDensity).roundToInt().coerceAtLeast(15), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, LinearLayout.LayoutParams(-2, -2))
            node.words("unit")?.let { addView(line(Level.SMALL, R.color.token_text_tertiary, it), LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(3) }) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(2) })
        node.optJSONObject("delta")?.let { delta ->
            val direction = delta.words("direction")
            val mark = when (direction) { "up" -> "↑ "; "down" -> "↓ "; else -> "" }
            // Whether a change is good is the author's to say; without it, it is only a change.
            val tone = when (delta.opt("good")) { true -> "success"; false -> "error"; else -> null }
            addView(badge(mark + delta.words("value").orEmpty(), tone), LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.dp(4) })
        }
        node.words("caption")?.let { addView(line(Level.MINI, R.color.token_text_tertiary, it), LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(4) }) }
    }

    private fun progress(node: JSONObject): View = column(6).apply {
        val bar = ViewTreeProgress(context, node.words("tone"))
        val said = context.text(Level.SMALL, R.color.token_text_primary, DesignFonts.medium)
        addView(LinearLayout(context).apply {
            val name = context.text(Level.SMALL, R.color.token_text_secondary)
            node.words("label")?.let { follow(name, it) }
            addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            addView(said, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(8) })
        })
        addView(bar)
        isScreenReaderFocusable = true
        val most = node.finite("max")?.takeIf { it > 0 } ?: 100.0
        updates += { state ->
            val share = (ViewTree.figure(node.opt("value"), state).coerceIn(0.0, most) / most).toFloat()
            bar.show(share)
            said.text = node.words("valueText")?.let { ViewTree.fill(it, state) } ?: "${(share * 100).roundToInt()}%"
        }
    }

    private fun facts(node: JSONObject): View = column(0).apply {
        node.optJSONArray("items").nodes().forEachIndexed { i, item ->
            if (i > 0) addView(rule())
            addView(LinearLayout(context).apply {
                isScreenReaderFocusable = true
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(9), 0, context.dp(9))
                addView(line(Level.SMALL, R.color.token_text_tertiary, item.words("label").orEmpty()), LinearLayout.LayoutParams(0, -2, 2f))
                addView(ViewTreeLayout(context, ViewTreeLayout.Kind.ROW, context.dp(6), "center", "end").apply {
                    addView(line(Level.SMALL, R.color.token_text_primary, item.words("value").orEmpty(), DesignFonts.medium).apply {
                        gravity = Gravity.END
                        if (item.optBoolean("mono")) typeface = Typeface.MONOSPACE
                        tone(item.words("tone"))?.let(::setTextColor)
                    })
                    item.words("badge")?.let { addView(badge(it, item.words("tone"))) }
                }, LinearLayout.LayoutParams(0, -2, 3f).apply { marginStart = context.dp(12) })
            })
        }
    }

    private fun table(node: JSONObject): View {
        val columns = node.optJSONArray("columns").strings()
        val rows = node.optJSONArray("rows")?.let { all -> (0 until all.length()).mapNotNull(all::optJSONArray) }.orEmpty()
        val asked = node.optJSONArray("align").strings()
        fun raw(cell: Any?) = if (cell is JSONObject) cell.opt("text") else cell
        // A column of figures lines up on the right unless the author says otherwise.
        val ends = columns.indices.map { at ->
            asked.getOrNull(at) ?: if (at > 0 && rows.isNotEmpty() && rows.all { row -> raw(row.opt(at)).let { it is Number || (it is String && FIGURES.matches(it)) } }) "right" else "left"
        }
        // Each column gets the width its longest cell asks for, within bounds, so words wrap before figures do.
        val weights = columns.indices.map { at -> (rows.map { raw(it.opt(at))?.toString()?.length ?: 1 } + columns[at].length).max().coerceIn(4, 18).toFloat() }
        fun side(at: Int) = when (ends[at]) { "right" -> Gravity.END; "center" -> Gravity.CENTER_HORIZONTAL; else -> Gravity.START }
        fun row(cell: (Int) -> View) = LinearLayout(context).apply {
            isScreenReaderFocusable = true
            setPadding(0, context.dp(7), 0, context.dp(7))
            columns.indices.forEach { at -> addView(cell(at), LinearLayout.LayoutParams(0, -2, weights[at]).apply { if (at > 0) marginStart = context.dp(10) }) }
        }
        return column(0).apply {
            addView(row { at -> line(Level.MINI, R.color.token_text_tertiary, columns[at], DesignFonts.medium).apply { gravity = side(at) } })
            rows.forEach { cells ->
                addView(rule())
                addView(row { at ->
                    val cell = cells.opt(at)
                    val own = cell as? JSONObject
                    val template = when (val value = raw(cell)) { null, JSONObject.NULL -> "—"; is Number -> ViewTree.format(value.toDouble()); else -> value.toString() }
                    val words = line(Level.SMALL, if (at == 0) R.color.token_text_primary else R.color.token_text_secondary, template).apply {
                        gravity = side(at)
                        if (own?.optBoolean("mono") == true) typeface = Typeface.MONOSPACE
                        tone(own?.words("tone"))?.let(::setTextColor)
                    }
                    own?.words("badge")?.let { mark ->
                        ViewTreeLayout(context, ViewTreeLayout.Kind.ROW, context.dp(4), "center", if (ends[at] == "right") "end" else null).apply { addView(words); addView(badge(mark, own.words("tone"))) }
                    } ?: words
                })
            }
        }
    }

    private fun titled(title: String?, content: View): View = if (title == null) content else column(8).apply {
        addView(line(Level.SMALL, R.color.token_text_primary, title, DesignFonts.medium).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(content)
    }

    private fun chart(node: JSONObject): View {
        val chart = ViewTreeChart(context, node)
        if (chart.legend.isEmpty()) return titled(node.words("title"), chart)
        return column(8).apply {
            addView(titled(node.words("title"), chart))
            addView(ViewTreeLayout(context, ViewTreeLayout.Kind.ROW, context.dp(12), "center").apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                chart.legend.forEach { (name, color) -> addView(context.text(Level.MINI, R.color.token_text_tertiary).apply {
                    text = name
                    compoundDrawablePadding = context.dp(5)
                    setCompoundDrawablesRelative(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setBounds(0, 0, context.dp(8), context.dp(8)) }, null, null, null)
                }) }
            })
        }
    }

    /** A value that lives under the author's key when there is one, else with this view. */
    private inner class Own(private val key: String?, start: Any?) {
        private var kept: Any? = start
        fun of(state: ViewState): Any? = key?.takeIf(ViewTree::isKey)?.let(state::get) ?: kept
        fun put(value: Any?) {
            kept = value
            if (ViewTree.isKey(key)) change(state + (key!! to value)) else update()
        }
    }

    private fun tabs(node: JSONObject): View = column(12).apply {
        val items = node.optJSONArray("items").nodes()
        if (items.isEmpty()) return@apply
        val ids = items.map { it.words("id").orEmpty() }
        val own = Own(node.words("bind"), node.words("active").takeIf(ids::contains) ?: ids.first())
        addView(choices(items.map { it.words("id").orEmpty() to listOfNotNull(it.words("label"), it.words("badge")).joinToString(" ") }, { own.of(it).takeIf(ids::contains) ?: ids.first() }, own::put))
        val pages = items.map { item -> column(12).also { fill(it, item.optJSONArray("body")); addView(it) } }
        updates += { state ->
            val at = ids.indexOf(own.of(state)).coerceAtLeast(0)
            pages.forEachIndexed { i, page -> show(page, i == at) }
        }
    }

    /** A capsule of choices, the chosen one lifted. Choices that do not fit side by side stand one under another. */
    private fun choices(options: List<Pair<String, String>>, chosen: (ViewState) -> Any?, onPick: (String) -> Unit): View {
        val upright = options.sumOf { it.second.length + 3 } * resources.configuration.fontScale > MOST_IN_ONE_ROW
        return LinearLayout(context).apply {
            orientation = if (upright) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            background = roundRect(ink.track, context.dp(CHOICE_RADIUS_DP).toFloat())
            val pad = context.dp(3)
            setPadding(pad, pad, pad, pad)
            options.forEach { (id, label) ->
                val option = context.text(Level.SMALL, R.color.token_text_secondary, DesignFonts.medium).apply {
                    follow(this, label)
                    gravity = Gravity.CENTER
                    minHeight = context.dp(38)
                    setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(6))
                    setOnClickListener { SurfaceTick.SELECT.on(it); onPick(id) }
                    role(this, android.widget.RadioButton::class.java.name)
                }
                val lifted = roundRect(context.getColor(R.color.token_bg_brand_solid), context.dp(CHOICE_RADIUS_DP - 3).toFloat())
                updates += { state ->
                    val on = chosen(state) == id
                    option.isSelected = on
                    option.background = if (on) lifted else null
                    option.setTextColor(if (on) Color.WHITE else context.getColor(R.color.token_text_secondary))
                }
                addView(option, if (upright) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -1, 1f))
            }
        }
    }

    private fun role(view: View, name: String) {
        view.accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = name
                info.isCheckable = true
                info.isChecked = host.isSelected
            }
        }
    }

    private fun collapse(node: JSONObject): View = column(0).apply {
        val own = Own(node.words("bind"), node.optBoolean("open"))
        val arrow = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_down_small)
            imageTintList = ColorStateList.valueOf(ink.quiet)
        }
        val head = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(48)
            pressedFill(radius = context.dp(12).toFloat())
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(line(Level.REGULAR, R.color.token_text_primary, node.words("title").orEmpty(), DesignFonts.medium))
                node.words("subtitle")?.let { addView(line(Level.MINI, R.color.token_text_tertiary, it)) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(arrow, LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply { marginStart = context.dp(8) })
            setOnClickListener { SurfaceTick.SELECT.on(it); own.put(!ViewTree.truthy(own.of(state))) }
        }
        val body = column(12).apply { setPadding(0, context.dp(4), 0, context.dp(4)); fill(this, node.optJSONArray("body")) }
        val turn = surf.comma.android.ui.theme.DesignSpring(arrow, androidx.dynamicanimation.animation.DynamicAnimation.ROTATION, surf.comma.android.ui.theme.SurfaceSpec.openAlong)
        addView(head)
        addView(body)
        updates += { state ->
            val open = ViewTree.truthy(own.of(state))
            if (open != body.isVisible || !isLaidOut) if (isLaidOut) turn.animateTo(if (open) 180f else 0f) else arrow.rotation = if (open) 180f else 0f
            show(body, open)
            ViewCompat.setStateDescription(head, context.getString(if (open) R.string.widget_expanded else R.string.widget_collapsed))
        }
    }

    private fun toggle(node: JSONObject): View = LinearLayout(context).apply {
        val key = node.words("bind")
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(48)
        pressedFill(radius = context.dp(12).toFloat())
        val check = node.words("style") == "check"
        val mark = if (check) null else SettingsSwitch(context)
        val box = if (check) ImageView(context).apply { setPadding(context.dp(3), context.dp(3), context.dp(3), context.dp(3)) } else null
        box?.let { addView(it, LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply { marginEnd = context.dp(10) }) }
        val label = line(Level.REGULAR, R.color.token_text_primary, node.words("label").orEmpty())
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            node.words("note")?.let { addView(line(Level.MINI, R.color.token_text_tertiary, it)) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        mark?.let { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(12) }) }
        role(this, if (check) android.widget.CheckBox::class.java.name else android.widget.Switch::class.java.name)
        setOnClickListener {
            if (!ViewTree.isKey(key)) return@setOnClickListener
            SurfaceTick.SELECT.on(it)
            change(state + (key!! to !ViewTree.truthy(state[key])))
        }
        updates += { state ->
            val on = ViewTree.truthy(state[key])
            isSelected = on
            mark?.set(on, animate = isLaidOut)
            box?.apply {
                background = GradientDrawable().apply {
                    cornerRadius = context.dp(7).toFloat()
                    if (on) setColor(ink.brand) else setStroke(context.dp(1.5f), ink.faint(0.3f))
                }
                setImageResource(if (on) R.drawable.ic_action_check else 0)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
            }
            if (check) label.setTextColor(context.getColor(if (on) R.color.token_text_tertiary else R.color.token_text_primary))
        }
    }

    private class Scale(node: JSONObject) {
        val least = node.finite("min") ?: 0.0
        val most = (node.finite("max") ?: 100.0).coerceAtLeast(least)
        val step = node.finite("step")?.takeIf { it > 0 } ?: 1.0
        val unit = node.words("unit").orEmpty()
        val key = node.words("bind")
        fun of(state: ViewState) = (if (key in state) ViewTree.number(state[key]) else least).coerceIn(least, most)
        fun say(value: Double) = ViewTree.format(value) + unit
    }

    private fun slider(node: JSONObject): View = column(2).apply {
        val scale = Scale(node)
        val said = context.text(Level.SMALL, R.color.token_text_primary, DesignFonts.medium)
        val name = line(Level.SMALL, R.color.token_text_secondary, node.words("label").orEmpty())
        addView(LinearLayout(context).apply {
            addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            addView(said, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(8) })
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        })
        val steps = ((scale.most - scale.least) / scale.step).coerceIn(1.0, MOST_STEPS).roundToInt()
        val bar = Slider(context).apply {
            max = steps
            splitTrack = false
            setPadding(context.dp(12), 0, context.dp(12), 0)
            val round = context.dp(3).toFloat()
            progressDrawable = LayerDrawable(arrayOf(roundRect(ink.track, round), ClipDrawable(roundRect(ink.brand, round), Gravity.START, ClipDrawable.HORIZONTAL))).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
                for (i in 0..1) { setLayerHeight(i, context.dp(6)); setLayerGravity(i, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL) }
            }
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(context.dp(24), context.dp(24))
                setColor(Color.WHITE)
                setStroke(context.dp(1), ink.faint(0.12f))
            }
            thumbOffset = context.dp(12)
            contentDescription = node.words("label")
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updating || !ViewTree.isKey(scale.key)) return
                    val value = if (progress == steps) scale.most else ViewTree.step(scale.least, progress * scale.step, scale.least, scale.most)
                    if (steps <= MOST_TICKS) SurfaceTick.SELECT.on(bar)
                    change(state + (scale.key!! to value))
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        addView(bar, ViewGroup.LayoutParams(-1, context.dp(40)))
        updates += { state ->
            val value = scale.of(state)
            said.text = scale.say(value)
            bar.stateDescription = scale.say(value)
            ((value - scale.least) / scale.step).roundToInt().let { if (bar.progress != it) bar.progress = it }
        }
    }

    /** A slider in a page that scrolls and is swiped: a touch on it is its own until the finger turns up or down. */
    @SuppressLint("AppCompatCustomView", "ViewConstructor", "ClickableViewAccessibility")
    private class Slider(context: Context) : SeekBar(context) {
        private var downX = 0f
        private var downY = 0f
        private var sideways = false
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    sideways = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                android.view.MotionEvent.ACTION_MOVE -> if (!sideways) {
                    val across = kotlin.math.abs(event.x - downX)
                    val down = kotlin.math.abs(event.y - downY)
                    if (across > slop / 2) sideways = true
                    else if (down > slop / 2) { parent?.requestDisallowInterceptTouchEvent(false); return true }
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private fun stepper(node: JSONObject): View = LinearLayout(context).apply {
        val scale = Scale(node)
        gravity = Gravity.CENTER_VERTICAL
        addView(line(Level.REGULAR, R.color.token_text_primary, node.words("label").orEmpty()), LinearLayout.LayoutParams(0, -2, 1f))
        val said = context.text(Level.REGULAR, R.color.token_text_primary, DesignFonts.medium).apply {
            gravity = Gravity.CENTER
            minWidth = context.dp(44)
            fontFeatureSettings = "tnum"
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun press(glyph: String, by: Double, name: Int) = context.text(Level.LARGE, R.color.token_text_primary).apply {
            text = glyph
            gravity = Gravity.CENTER
            background = roundRect(ink.track, context.dp(20).toFloat())
            contentDescription = context.getString(name, node.words("label").orEmpty())
            tactile()
            setOnClickListener {
                if (!ViewTree.isKey(scale.key)) return@setOnClickListener
                SurfaceTick.SELECT.on(it)
                change(state + (scale.key!! to ViewTree.step(scale.of(state), by, scale.least, scale.most)))
            }
        }
        val less = press("−", -scale.step, R.string.widget_less)
        val more = press("+", scale.step, R.string.widget_more)
        val size = context.dp(40)
        addView(less, LinearLayout.LayoutParams(size, size).apply { marginStart = context.dp(12) })
        addView(said)
        addView(more, LinearLayout.LayoutParams(size, size))
        updates += { state ->
            val value = scale.of(state)
            said.text = scale.say(value)
            for ((view, on) in listOf(less to (value > scale.least), more to (value < scale.most))) { view.isEnabled = on; view.alpha = if (on) 1f else 0.4f }
        }
    }

    private fun segmented(node: JSONObject): View {
        val key = node.words("bind")
        val options = node.optJSONArray("options").nodes().map { it.words("value").orEmpty() to it.words("label").orEmpty() }
        return titled(node.words("label"), choices(options, { ViewTree.format(it[key]) }) { if (ViewTree.isKey(key)) change(state + (key!! to it)) })
    }

    private fun diff(node: JSONObject): View {
        val text = SpannableStringBuilder()
        node.optJSONArray("segments").nodes().forEach { segment ->
            val from = text.length
            text.append(segment.words("text").orEmpty())
            val spans = when (segment.opt("kind")) {
                "add" -> listOf(ForegroundColorSpan(context.getColor(R.color.token_inbox_badge_success_fg)), BackgroundColorSpan(context.getColor(R.color.token_inbox_badge_success_bg)))
                "del" -> listOf(ForegroundColorSpan(ink.quiet), StrikethroughSpan())
                else -> emptyList()
            }
            spans.forEach { text.setSpan(it, from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        return titled(node.words("title"), context.text(Level.REGULAR, R.color.token_text_secondary).apply { this.text = text })
    }

    private fun button(node: JSONObject): View {
        val variant = node.words("variant")
        val action = node.optJSONObject("action")
        val primary = variant == "primary"
        return line(Level.REGULAR, R.color.token_text_primary, node.words("label").orEmpty(), DesignFonts.medium).apply {
            gravity = Gravity.CENTER
            minHeight = context.dp(44)
            minWidth = context.dp(72)
            setPadding(context.dp(18), context.dp(8), context.dp(18), context.dp(8))
            if (primary) setTextColor(Color.WHITE)
            val round = context.dp(22).toFloat()
            background = when (variant) {
                "primary" -> roundRect(ink.brand, round)
                "ghost" -> null
                else -> roundRect(ink.track, round)
            }
            if (variant == "ghost") setTextColor(ink.brand)
            role(this)
            tactile()
            if (action?.has("request") == true && !host.proposes) { isEnabled = false; alpha = 0.4f }
            setOnClickListener {
                val outcome = ViewTree.act(action, state)
                (if (outcome.request != null) SurfaceTick.CONFIRM else SurfaceTick.SELECT).on(it)
                change(outcome.state)
                outcome.request?.let(host::propose)
                outcome.link?.let(host::open)
            }
        }
    }

    private fun role(view: View) = ViewCompat.setAccessibilityDelegate(view, object : androidx.core.view.AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Button::class.java.name
        }
    })

    private fun link(node: JSONObject): View = LinearLayout(context).apply {
        val href = node.words("href")?.takeIf(DynamicUiEvent::isOpenableLink)
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(48)
        pressedFill(radius = context.dp(12).toFloat())
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(line(Level.REGULAR, R.color.token_text_primary, node.words("label").orEmpty(), DesignFonts.medium))
            node.words("detail")?.let { addView(line(Level.MINI, R.color.token_text_tertiary, it)) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (href == null) return@apply
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_arrow_up_right)
            imageTintList = ColorStateList.valueOf(ink.quiet)
        }, LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply { marginStart = context.dp(8) })
        role(this)
        setOnClickListener { host.open(href) }
    }

    private fun unknown(node: JSONObject): View =
        if (node.optJSONArray("children").nodes().isNotEmpty()) column(8).also { fill(it, node.optJSONArray("children")) }
        else context.text(Level.SMALL, R.color.token_text_tertiary).apply {
            text = listOfNotNull(node.words("title") ?: node.words("label") ?: node.words("text"), context.getString(R.string.widget_part_newer)).joinToString("\n")
        }

    private companion object {
        /** These are as wide as their words; everything else takes the card's width. */
        val OWN_SIZE = setOf("badge", "button")
        val STATES = setOf("brand", "success", "warning", "error")
        const val LARGE_TEXT = 1.3f
        const val LARGEST_TEXT = 1.8f
        const val CHOICE_RADIUS_DP = 14
        const val MOST_IN_ONE_ROW = 40f
        const val MOST_STEPS = 10_000.0
        const val MOST_TICKS = 40
        val FIGURES = Regex("[-+−]?[$€£¥₹]?\\d[\\d,.\\s]*(%|[a-zA-Z°]{0,4})")
    }
}
