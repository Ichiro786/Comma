package surf.comma.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.customview.widget.ExploreByTouchHelper
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import surf.comma.android.R
import surf.comma.android.performance.FrameScene
import surf.comma.android.scroll.widget.LinearLayoutManager
import surf.comma.android.scroll.widget.RecyclerView
import surf.comma.android.tasks.list.searchField
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.dpf
import surf.comma.android.ui.kit.label
import surf.comma.android.ui.kit.rounded
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceSpec
import surf.comma.android.ui.theme.SurfaceTick
import surf.comma.android.ui.widget.GlassBackdrop
import surf.comma.android.ui.widget.GlassPage
import surf.comma.android.ui.widget.LiquidGlass
import surf.comma.android.ui.widget.SurfaceHost
import surf.comma.android.ui.widget.SurfaceMotion
import surf.comma.android.ui.widget.solidSurface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What an [EmojiPanel] opens for, in the window: the control it grows [from], the [message] it answers and its [words]. */
class EmojiAnchor(val from: RectF, val message: RectF, val words: CharSequence)

/** Where the panel goes: beside the message, on the side with more room, and as tall as that room lets it be. */
internal fun emojiPanelPlace(message: RectF, screen: RectF, widthPx: Float, tallPx: Float, leastPx: Float, gap: Float): RectF {
    val above = message.top - gap - screen.top
    val below = screen.bottom - gap - message.bottom
    val height = min(tallPx, max(max(above, below), leastPx)).coerceAtMost(screen.height())
    val top = when {
        below >= height -> message.bottom + gap
        above >= height -> message.top - gap - height
        // A message taller than the screen leaves no side: the panel lies at the foot, and says what it answers.
        else -> screen.bottom - height
    }
    val left = message.left.coerceIn(screen.left, max(screen.left, screen.right - widthPx))
    return RectF(left, top, left + widthPx, top + height)
}

/**
 * Every emoji, to react with: a glass panel that grows out of the control that asked for it, next to the message it
 * answers and never over it. When there is no room beside the message, a line of its words stands at the panel's top.
 *
 * The ones used most come first. A tab for each group slides with the grid; a search in English or Chinese narrows
 * it. Holding a hand or a person shows its skin tones, and the finger may slide on to one. A tap outside, a drag on
 * the panel's top or past the grid's end, or back closes it.
 */
class EmojiPanel(private val activity: ComponentActivity, private val anchor: EmojiAnchor, private val onPick: (String) -> Unit) {
    private val radius = activity.dpf(SurfaceSpec.DIALOG_RADIUS_DP)
    private val list = RecyclerView(activity)
    private val rows = ArrayList<Any>()
    private var catalog: EmojiCatalog? = null
    private var starts = IntArray(0)
    private val chinese = activity.resources.configuration.locales[0].language == "zh"
    private val layout = LinearLayoutManager(activity)
    internal val field: EditText
    private val tabs = Tabs()
    private val reference = activity.label(Level.MINI, R.color.token_text_tertiary, lines = 1).apply {
        ellipsize = TextUtils.TruncateAt.END
        text = activity.getString(R.string.emoji_reacting_to, anchor.words.toString().replace(Regex("\\s+"), " ").trim())
        setPadding(activity.dp(18), 0, activity.dp(18), activity.dp(6))
    }
    private val none = activity.label(Level.SMALL, R.color.token_text_tertiary).apply {
        setText(R.string.emoji_none)
        gravity = Gravity.CENTER
        isVisible = false
    }
    private val card = PanelCard()
    private val light = card.solidSurface(radius)
    private val root = object : FrameLayout(activity) {
        override fun dispatchTouchEvent(event: MotionEvent) = motion.isLeaving || super.dispatchTouchEvent(event)
    }
    private val motion = SurfaceMotion(card, SurfaceSpec.MENU_ENTER_SCALE)
    private val host = SurfaceHost(activity, root, object : SurfaceHost.Back {
        override fun progressed(progress: Float, edge: Int) = motion.backProgressed(progress, edge)
        override fun cancelled() = motion.backCancelled()
        override fun invoked() = dismiss()
    }, always = true, scene = FrameScene.EMOJI)
    private val slide = DesignSpring(list, DynamicAnimation.TRANSLATION_X, SurfaceSpec.settle)
    private val tones = Tones()
    private var place = RectF()
    private var keyboard = 0

    init {
        val search = searchField(activity, activity.getString(R.string.emoji_search))
        field = (0 until search.childCount).firstNotNullOf { search.getChildAt(it) as? EditText }
        field.doAfterTextChanged { refill() }
        list.layoutManager = layout
        list.adapter = Rows()
        list.itemAnimator = null
        list.clipToPadding = false
        list.setPadding(activity.dp(8), 0, activity.dp(8), activity.dp(12))
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = followScroll()
        })
        card.addView(View(activity).apply {
            background = rounded(activity.getColor(R.color.token_border_primary), activity.dpf(2.5f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(activity.dp(36), activity.dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = activity.dp(8); bottomMargin = activity.dp(8)
        })
        card.addView(reference, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(42)).apply {
            marginStart = activity.dp(12); marginEnd = activity.dp(12)
        })
        card.addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(TABS_DP)).apply {
            marginStart = activity.dp(8); marginEnd = activity.dp(8); topMargin = activity.dp(4)
        })
        card.addView(FrameLayout(activity).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(none, FrameLayout.LayoutParams(-1, activity.dp(96)))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        card.accessibilityPaneTitle = activity.getString(R.string.emoji_title)
        root.clipChildren = false
        root.isClickable = true
        root.contentDescription = activity.getString(R.string.shell_close)
        root.setOnClickListener { dismiss() }
        root.addView(card, FrameLayout.LayoutParams(0, 0))
        root.addView(tones, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, activity.dp(CELL_DP + 8)))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val height = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (height != keyboard) { keyboard = height; settle() }
            insets
        }
        host.onShown = ::open
        host.onDestroyed = motion::cancel
        activity.lifecycleScope.launch {
            catalog = EmojiCatalog.load(activity)
            refill()
        }
    }

    fun show() {
        if (LiquidGlass.enabled) page = GlassPage.of(activity.window.decorView)
        host.show()
    }

    /** The page under the panel, as it was before the panel came. */
    private var page: GlassPage? = null

    fun dismiss() = dismiss(0f)

    private fun dismiss(speed: Float) {
        if (motion.isLeaving) return
        tones.hide()
        if (field.hasFocus()) {
            activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
        }
        motion.close(speed) { host.remove() }
    }

    private fun open() {
        lay()
        // Out of the control that asked for it, wherever on the panel's edge that is.
        card.post {
            motion.open((anchor.from.centerX() - place.left).coerceIn(0f, place.width()), (anchor.from.centerY() - place.top).coerceIn(0f, place.height()))
        }
    }

    /** Puts the panel beside the message, clear of the bars and the keyboard. */
    private fun lay() {
        val bars = ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val edge = activity.dpf(12f)
        val screen = RectF(edge + (bars?.left ?: 0), edge + (bars?.top ?: 0), root.width - edge - (bars?.right ?: 0),
            root.height - edge - max(bars?.bottom ?: 0, keyboard))
        val message = RectF(anchor.message)
        if (!message.intersect(screen)) message.set(screen.left, screen.top, screen.right, screen.top)
        place = emojiPanelPlace(message, screen, min(screen.width(), activity.dpf(WIDTH_DP)), activity.dpf(TALL_DP), activity.dpf(LEAST_DP),
            activity.dpf(8f))
        reference.isVisible = RectF.intersects(place, message) || keyboard > 0
        card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply {
            width = place.width().toInt(); height = place.height().toInt()
            leftMargin = place.left.toInt(); topMargin = place.top.toInt()
            gravity = Gravity.TOP or Gravity.LEFT
        }
        page?.let { card.background = GlassBackdrop(activity, it, RectF(place), radius) }
    }

    /** The keyboard came or went: the panel springs to its new place from where it is. */
    private fun settle() {
        if (root.width == 0 || motion.isLeaving) return
        val was = place.top
        lay()
        motion.carry(was - place.top)
    }

    private fun refill() {
        val all = catalog ?: return
        val query = field.text.toString()
        rows.clear()
        if (query.isBlank()) {
            val recent = EmojiRecents.of(activity, RECENT).map { text -> all.of(text) ?: plain(all, text) }
            val sections = (if (recent.isEmpty()) emptyList() else listOf(R.string.emoji_group_recent to recent)) +
                all.groups.mapIndexed { index, group -> GROUPS.getOrElse(index) { R.string.emoji_title } to group }
            starts = IntArray(sections.size)
            sections.forEachIndexed { index, (title, group) ->
                starts[index] = rows.size
                rows.add(activity.getString(title))
                // Each group starts a row of its own.
                rows.addAll(group.chunked(COLUMNS))
            }
            tabs.set((if (recent.isEmpty()) emptyList() else listOf(RECENT_GLYPH to R.string.emoji_group_recent)) +
                all.groups.mapIndexed { index, group -> group.first().text to GROUPS.getOrElse(index) { R.string.emoji_title } })
        } else {
            starts = IntArray(0)
            rows.addAll(all.search(query).chunked(COLUMNS))
        }
        tabs.isVisible = query.isBlank()
        none.isVisible = rows.isEmpty()
        @Suppress("NotifyDataSetChanged") list.adapter?.notifyDataSetChanged()
        list.scrollToPosition(0)
        followScroll()
    }

    /** One used in a tone is not in the catalogue by itself: it goes by the name of its plain one. */
    private fun plain(all: EmojiCatalog, text: String): Emoji {
        val bare = text.codePoints().filter { it !in TONE_POINTS }.toArray().joinToString("") { String(Character.toChars(it)) }
        return (all.of(bare) ?: all.of(bare + "\uFE0F"))?.let { Emoji(text, it.chinese, it.english, "") } ?: Emoji(text, text, text, "")
    }

    private fun followScroll() {
        if (starts.isEmpty()) return
        val first = layout.findFirstVisibleItemPosition().coerceAtLeast(0)
        tabs.select(starts.indexOfLast { it <= first }.coerceAtLeast(0))
    }

    private fun jump(section: Int) {
        val from = tabs.selected
        if (section == from) return
        SurfaceTick.SELECT.on(card)
        list.stopScroll()
        layout.scrollToPositionWithOffset(starts[section], 0)
        tabs.select(section)
        // The new group comes in from the side its tab is on.
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            slide.cancel()
            list.translationX = activity.dpf(28f) * if (section > from) 1 else -1
        }
        slide.animateTo(0f)
    }

    private fun picked(emoji: String) {
        SurfaceTick.SELECT.on(card)
        EmojiRecents.used(activity, emoji)
        dismiss()
        onPick(emoji)
    }

    private inner class Rows : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = RowHolder(if (viewType == 0) {
            activity.label(Level.MINI, R.color.token_text_tertiary, DesignFonts.medium).apply {
                setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(4))
                isAccessibilityHeading = true
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        } else EmojiRow(parent.context, chinese, ::picked, tones))

        @Suppress("UNCHECKED_CAST")
        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            when (val row = rows[position]) {
                is String -> (holder.itemView as TextView).text = row
                else -> (holder.itemView as EmojiRow).run { tone = EmojiRecents.tone(activity); emoji = row as List<Emoji> }
            }
        }
    }

    private class RowHolder(view: View) : RecyclerView.ViewHolder(view)

    /** The groups, each shown by its first emoji; the mark under the chosen one slides to it. */
    private inner class Tabs : LinearLayout(activity) {
        private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = activity.getColor(R.color.token_surface_ink) }
        private var at = 0f
        private val spring = DesignSpring(this, object : androidx.dynamicanimation.animation.FloatPropertyCompat<Tabs>("emojiTab") {
            override fun getValue(tabs: Tabs) = tabs.at
            override fun setValue(tabs: Tabs, value: Float) { tabs.at = value; tabs.invalidate() }
        }, SurfaceSpec.settle, 0.002f)
        var selected = 0
            private set

        init { setWillNotDraw(false) }

        fun set(glyphs: List<Pair<String, Int>>) {
            if (childCount == glyphs.size) return
            removeAllViews()
            glyphs.forEachIndexed { index, (glyph, name) ->
                addView(TextView(activity).apply {
                    text = glyph
                    textSize = 18f
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    contentDescription = activity.getString(name)
                    setOnClickListener { jump(index) }
                }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            }
            selected = 0
            spring.cancel()
            at = 0f
            mark()
        }

        fun select(index: Int) {
            if (index == selected) return
            selected = index
            spring.animateTo(index.toFloat())
            mark()
        }

        private fun mark() {
            for (index in 0 until childCount) getChildAt(index).run { isSelected = index == selected; alpha = if (index == selected) 1f else 0.6f }
        }

        override fun onDraw(canvas: Canvas) {
            if (childCount == 0) return
            val cell = width / childCount.toFloat()
            val size = min(cell, height.toFloat()) - activity.dp(2)
            val centre = cell * (at + 0.5f)
            canvas.drawRoundRect(centre - size / 2f, (height - size) / 2f, centre + size / 2f, (height + size) / 2f, size * 0.36f, size * 0.36f, mark)
        }
    }

    /** The tones of the emoji being held, over it; the finger that holds it may slide to one and let go. */
    internal inner class Tones : LinearLayout(activity) {
        private var over = -1
        private var shown: List<String> = emptyList()
        private val motion = SurfaceMotion(this, SurfaceSpec.MENU_ENTER_SCALE)

        init {
            visibility = GONE
            setPadding(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(4))
            background = rounded(activity.getColor(R.color.token_bg_tertiary), activity.dpf(SurfaceSpec.CARD_RADIUS_DP))
            elevation = activity.dpf(12f)
        }

        /** Shows them over ([x], [y]) in the window. False when this emoji has none. */
        fun show(emoji: String, x: Float, y: Float): Boolean {
            shown = EmojiTones.of(emoji, Paint()::hasGlyph)
            if (shown.isEmpty()) return false
            SurfaceTick.HOLD.on(this)
            removeAllViews()
            over = -1
            shown.forEachIndexed { tone, text ->
                addView(TextView(activity).apply {
                    this.text = text
                    textSize = 26f
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    contentDescription = activity.getString(R.string.emoji_tone, tone)
                    setOnClickListener { choose(tone) }
                }, LayoutParams(activity.dp(CELL_DP), activity.dp(CELL_DP)))
            }
            visibility = VISIBLE
            measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(activity.dp(CELL_DP + 8), MeasureSpec.EXACTLY))
            val left = (x - measuredWidth / 2f).coerceIn(place.left, max(place.left, place.right - measuredWidth))
            layoutParams = (layoutParams as FrameLayout.LayoutParams).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                leftMargin = left.toInt()
                topMargin = (y - measuredHeight - activity.dp(28)).toInt().coerceAtLeast(0)
            }
            motion.open(x - left, measuredHeight.toFloat())
            return true
        }

        fun slide(rawX: Float) {
            val at = IntArray(2).also(::getLocationOnScreen)
            val index = ((rawX - at[0] - paddingLeft) / activity.dp(CELL_DP)).toInt().takeIf { it in shown.indices && rawX >= at[0] } ?: -1
            if (index == over) return
            over = index
            for (child in 0 until childCount) getChildAt(child).background =
                if (child == index) rounded(activity.getColor(R.color.token_surface_ink), activity.dpf(CELL_DP / 2f)) else null
            if (index >= 0) SurfaceTick.SELECT.on(this)
        }

        /** The finger let go: on a tone it is chosen; anywhere else they stay to be tapped. */
        fun release() { if (over >= 0) choose(over) }

        private fun choose(tone: Int) {
            EmojiRecents.setTone(activity, tone)
            val emoji = shown[tone]
            hide()
            picked(emoji)
        }

        fun hide() {
            if (visibility == VISIBLE) motion.close { visibility = GONE }
        }

        val isUp: Boolean get() = visibility == VISIBLE
    }

    /** The panel: a drag on its top, or on the grid once that has nothing left that way, moves it. */
    private inner class PanelCard : LinearLayout(activity) {
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var velocity: VelocityTracker? = null

        init {
            orientation = VERTICAL
            isClickable = true
            alpha = 0f
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            light.follow(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (tones.isUp) { tones.hide(); return false }
                downX = event.rawX
                downY = event.rawY
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain()
            }
            val moved = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
            velocity?.addMovement(moved)
            moved.recycle()
            return super.dispatchTouchEvent(event)
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && !tones.isUp) {
                val dy = event.rawY - downY
                if (abs(dy) > slop && abs(dy) > abs(event.rawX - downX)) {
                    val at = IntArray(2).also(list::getLocationOnScreen)
                    // Down is the way out. Up belongs to the grid, which stretches at its own end.
                    dragging = downY < at[1] || (dy > 0 && !list.canScrollVertically(-1))
                }
            }
            return dragging
        }

        @SuppressLint("ClickableViewAccessibility") // A drag, never a click.
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(event.rawY - downY) > slop) dragging = true
                    if (dragging) motion.drag(event.rawX - downX, event.rawY - downY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.computeCurrentVelocity(1000)
                    val vx = velocity?.xVelocity ?: 0f
                    val vy = velocity?.yVelocity ?: 0f
                    velocity?.recycle()
                    velocity = null
                    if (dragging && motion.release(vx, vy)) dismiss(vy)
                    dragging = false
                }
            }
            return true
        }
    }

    internal companion object {
        const val COLUMNS = 8
        const val CELL_DP = 42
        private const val RECENT = 16
        private const val TABS_DP = 40
        private const val WIDTH_DP = 380f
        private const val TALL_DP = 372f
        private const val LEAST_DP = 248f
        private const val RECENT_GLYPH = "🕘"
        private val TONE_POINTS = 0x1F3FB..0x1F3FF
        private val GROUPS = listOf(R.string.emoji_group_faces, R.string.emoji_group_people, R.string.emoji_group_nature, R.string.emoji_group_food,
            R.string.emoji_group_travel, R.string.emoji_group_activities, R.string.emoji_group_objects, R.string.emoji_group_symbols, R.string.emoji_group_flags)
    }
}

/** One row of the grid, drawn by itself: a view for each emoji would be eight times as many to lay out and bind. */
@SuppressLint("ViewConstructor")
internal class EmojiRow(
    context: Context,
    private val chinese: Boolean,
    private val onPick: (String) -> Unit,
    private val tones: EmojiPanel.Tones? = null,
) : View(context) {
    var emoji: List<Emoji> = emptyList()
        set(value) {
            field = value
            shown = value.map { EmojiTones.apply(it.text, tone) }
            pressed = -1
            helper.invalidateRoot()
            invalidate()
        }
    /** The tone the hands and people are shown in. */
    var tone = 0
    private var shown: List<String> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dp(28).toFloat()
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.token_text_primary)
    }
    private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.token_surface_ink) }
    private var pressed = -1
    private var holding = false
    private val hold = Runnable { if (pressed >= 0 && raise(pressed)) holding = true }
    private val helper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float) = at(x).takeIf { it >= 0 } ?: HOST_ID
        override fun getVisibleVirtualViews(ids: MutableList<Int>) { ids += emoji.indices }
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val shown = emoji.getOrNull(id)
            node.contentDescription = shown?.let { if (chinese) it.chinese else it.english }.orEmpty()
            node.className = android.widget.Button::class.java.name
            node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK)
            if (shown != null && EmojiTones.has(shown.text)) node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.emoji_tones)))
            val cell = width / EmojiPanel.COLUMNS
            @Suppress("DEPRECATION")
            node.setBoundsInParent(android.graphics.Rect(id * cell, 0, (id + 1) * cell, height))
        }
        override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean = when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> {
                shown.getOrNull(id)?.let(onPick)
                sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
                true
            }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> raise(id)
            else -> false
        }
    }

    init {
        ViewCompat.setAccessibilityDelegate(this, helper)
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(46))
    }

    private fun raise(index: Int): Boolean {
        val tones = tones ?: return false
        val item = emoji.getOrNull(index) ?: return false
        val at = IntArray(2).also(::getLocationInWindow)
        return tones.show(item.text, at[0] + width / EmojiPanel.COLUMNS * (index + 0.5f), at[1] + height / 2f)
    }

    private fun at(x: Float): Int = (x / (width / EmojiPanel.COLUMNS.toFloat())).toInt().takeIf { it in emoji.indices } ?: -1

    override fun dispatchHoverEvent(event: MotionEvent) = helper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = at(event.x)
                holding = false
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (holding) {
                parent?.requestDisallowInterceptTouchEvent(true)
                tones?.slide(event.rawX)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                val chosen = pressed.takeIf { !holding && it >= 0 && it == at(event.x) }
                pressed = -1
                invalidate()
                if (holding) tones?.release()
                if (chosen != null) { performClick(); onPick(shown[chosen]) }
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); pressed = -1; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        val cell = width / EmojiPanel.COLUMNS.toFloat()
        val baseline = height / 2f - (paint.ascent() + paint.descent()) / 2f
        shown.forEachIndexed { index, item ->
            val center = cell * (index + 0.5f)
            if (index == pressed) canvas.drawCircle(center, height / 2f, height / 2f, press)
            canvas.drawText(item, center, baseline, paint)
        }
    }
}
