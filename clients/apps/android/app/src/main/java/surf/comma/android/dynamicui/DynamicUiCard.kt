package surf.comma.android.dynamicui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import kotlinx.coroutines.Job
import kotlin.math.max
import kotlin.math.roundToInt
import surf.comma.android.R
import surf.comma.android.chat.live.LiveRowKinds
import surf.comma.android.chat.live.QuestionText
import surf.comma.android.chat.model.ChatMessage
import surf.comma.android.chat.model.ChatRole
import surf.comma.android.chat.render.ChatCardHeights
import surf.comma.android.chat.render.ChatCardRenderer
import surf.comma.android.chat.render.PreparedChatMessage
import surf.comma.android.settings.color
import surf.comma.android.settings.dp
import surf.comma.android.ui.ActionMenu
import surf.comma.android.ui.kit.tactile
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceTick
import surf.comma.android.ui.widget.AgentCardSurface
import surf.comma.android.ui.widget.CardStretch
import surf.comma.android.ui.widget.clearOf
import surf.comma.android.ui.widget.comeIn

/**
 * The card's type and geometry, shared by the view and [DynamicUiCardLayout] so they cannot disagree. Read the
 * typography when it is made: a page makes its own after the scale is configured.
 */
internal class DynamicUiCardStyle(context: Context) {
    private val metrics = context.resources.displayMetrics
    private fun dp(value: Float): Int = (value * metrics.density).roundToInt()

    val summary: QuestionText = DesignTypography.size(Level.REGULAR).let { size ->
        QuestionText(
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.sp, metrics),
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.lineHeightSp, metrics).roundToInt(),
            DesignFonts.inter(context, DesignFonts.regular),
        )
    }
    val padH = context.resources.getDimensionPixelSize(R.dimen.spacing_xl)
    val padV = dp(12f)
    val chevron = dp(20f)
    val chevronGap = dp(4f)
    val minHeight = dp(MIN_HEIGHT_DP)

    /** The summary's width in a card [cardWidthPx] wide. */
    fun textWidth(cardWidthPx: Int): Int = (cardWidthPx - padH * 2 - chevron - chevronGap).coerceAtLeast(1)

    /** The summary's height on its lines; the card is at least [minHeight] and centres a short summary in it. */
    fun textHeight(text: CharSequence, cardWidthPx: Int): Int = summary.height(text, textWidth(cardWidthPx))

    fun cardHeight(textHeight: Int): Int = max(minHeight, textHeight + padV * 2)

    private companion object {
        const val MIN_HEIGHT_DP = 72f
    }
}

/**
 * Card heights measured ahead of time from the summary, so a long summary shows whole, as on iOS. A widget that was
 * drawn before keeps the height it had, so the page does not move when it is read again.
 */
internal class DynamicUiCardLayout(context: Context) : ChatCardHeights {
    private val style = DynamicUiCardStyle(context)

    override fun bodyHeightPx(message: ChatMessage, rowWidthPx: Int, sideMarginPx: Int): Int? {
        if (message.cardKind != LiveRowKinds.INTERACTIVE_SUMMARY) return null
        val width = (rowWidthPx - sideMarginPx * 2).coerceAtLeast(1)
        val least = style.cardHeight(style.textHeight(message.text, width))
        val drawn = DynamicUiTarget.decode(message.cardPayload)?.let { drawn[it.id to width] } ?: 0
        return max(least, drawn)
    }

    companion object {
        private val drawn = android.util.LruCache<Pair<String, Int>, Int>(256)
        fun remember(contentId: String, widthPx: Int, heightPx: Int) { drawn.put(contentId to widthPx, heightPx) }
    }
}

/**
 * A message's generated UI in the transcript. A declarative widget is drawn there, live. Until it is read, and for a
 * widget only its own runtime can draw, the row is the widget's whole summary and a chevron: it starts no WebView, and
 * a press opens the widget in its own sheet. One the core gave no content for shows its summary and does nothing.
 */
internal class DynamicUiCardRenderer(override val viewType: Int) : ChatCardRenderer {
    override val kind = LiveRowKinds.INTERACTIVE_SUMMARY

    /** Used only where a page measures no [DynamicUiCardLayout]. */
    override fun bodyHeightDp(message: ChatMessage, cardWidthDp: Float) = CARD_HEIGHT_DP

    override fun create(context: Context): View = DynamicUiChatRow(context)

    override fun bind(view: View, item: PreparedChatMessage) = (view as DynamicUiChatRow).bind(item)

    private companion object {
        const val CARD_HEIGHT_DP = 72f
    }
}

@SuppressLint("ViewConstructor")
internal class DynamicUiChatRow(context: Context) : FrameLayout(context) {
    /** The page's widgets; null leaves the card its summary, with nothing to press. */
    var hostOf: () -> DynamicUiCards? = { null }
    private val style = DynamicUiCardStyle(context)
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        // Top, with the padding centring the text block: the chevron stays on the first line of a long summary.
        gravity = Gravity.TOP
        setPadding(style.padH, 0, style.padH, 0)
        AgentCardSurface.on(this)
        tactile()
    }
    private val summary = TextView(context).apply {
        style.summary.applyTo(this)
        setTextColor(context.color(R.color.token_text_primary))
    }
    /** What a card taller than the page keeps back, and the way to it. */
    private val more = TextView(context).apply {
        style.summary.applyTo(this)
        typeface = DesignFonts.inter(context, DesignFonts.medium)
        setTextColor(context.color(R.color.token_bg_brand_solid))
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        setPadding(0, 0, 0, context.dp(12))
        isVisible = false
        setOnClickListener {
            val widget = widget ?: return@setOnClickListener
            SurfaceTick.SELECT.on(this)
            widget.whole = !widget.whole
            requestLayout()
        }
    }
    private var item: PreparedChatMessage? = null
    private var target: DynamicUiTarget? = null
    private var widget: DynamicUiCards.Widget? = null
    private var live: ViewTreeView? = null
    private var reading: Job? = null

    private val stretch = CardStretch(this)

    init {
        card.addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_settings_chevron)
            imageTintList = ColorStateList.valueOf(context.color(R.color.token_fg_quaternary))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(style.chevron, style.chevron).apply {
            marginStart = style.chevronGap
            // Centred on the first line.
            topMargin = (style.summary.fontHeight - style.chevron) / 2
        })
        card.setOnClickListener { target?.let { hostOf()?.open(it) } }
        addView(card)
        addView(more)
    }

    fun bind(item: PreparedChatMessage) {
        val next = DynamicUiTarget.decode(item.message.cardPayload)
        val same = next != null && next == target && this.item?.message?.id == item.message.id
        this.item = item
        summary.text = item.message.text
        if (!same) {
            release()
            target = next
            widget = next?.let { hostOf()?.widget(it) }
            show(settle = false)
            if (isAttachedToWindow) read()
        }
        val opens = next != null && hostOf()?.opens == true
        card.isClickable = opens
        card.isEnabled = opens
        requestLayout()
    }

    /** The widget's own views, once it was read and is one this app draws; the summary until then. */
    private fun show(settle: Boolean) {
        val view = widget?.view(context)
        if (view === live && live?.parent === this) return
        live?.let(::removeView)
        live = view
        stretch.reset(from = if (settle && view != null) card.height else 0)
        card.isVisible = view == null
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
            view.contentDescription = item?.message?.text
            view.isScreenReaderFocusable = true
            hostOf()?.actions(item)?.forEach { (label, action) -> ViewCompat.addAccessibilityAction(view, label) { _, _ -> action(); true } }
            addView(view, 0)
            if (settle) view.comeIn() else view.alpha = 1f
        } else more.isVisible = false
        requestLayout()
    }

    private fun read() {
        val widget = widget ?: return
        reading?.cancel()
        reading = widget.read { show(settle = true) }
    }

    private fun release() {
        reading?.cancel()
        reading = null
        widget?.settle()
        live?.let(::removeView)
        live = null
        widget = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        read()
    }

    override fun onDetachedFromWindow() {
        reading?.cancel()
        reading = null
        widget?.settle()
        super.onDetachedFromWindow()
    }

    /** The app goes to the background: what was just changed is saved now, not after a pause that may never end. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) widget?.settle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val current = item
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val side = current?.sideMarginPx ?: 0
        val top = current?.topMarginPx ?: 0
        val cardWidth = (width - side * 2).coerceAtLeast(0)
        val widthSpec = MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY)
        live?.let { view ->
            measureLive(view, widthSpec)
            setMeasuredDimension(width, top + stretch.height)
            return
        }
        val height = current?.cellHeightPx ?: 0
        setMeasuredDimension(width, height)
        val cardHeight = (height - top).coerceAtLeast(0)
        val heightSpec = MeasureSpec.makeMeasureSpec(cardHeight, MeasureSpec.EXACTLY)
        card.measure(widthSpec, heightSpec)
        // Centre the text block from its own layout, whose height a recycled row's larger padding cannot clip. The
        // width is unchanged, so measuring again reuses that layout instead of laying the text out a second time.
        val text = summary.layout?.height ?: summary.measuredHeight
        val inset = ((cardHeight - text) / 2).coerceAtLeast(0)
        if (inset != card.paddingTop) {
            card.setPadding(style.padH, inset, style.padH, 0)
            card.measure(widthSpec, heightSpec)
        }
    }

    private fun measureLive(view: ViewTreeView, widthSpec: Int) {
        view.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val full = view.measuredHeight
        val limit = context.dp(TALLEST_DP)
        val folds = full > limit + context.dp(FOLD_SPARE_DP)
        val whole = widget?.whole == true
        more.isVisible = folds
        if (folds) {
            more.text = context.getString(if (whole) R.string.widget_show_less else R.string.widget_show_all)
            // What is kept back fades out under the words that bring it back.
            val fill = context.color(R.color.token_bg_secondary)
            more.background = if (whole) null else GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(clearOf(fill), fill, fill))
            more.measure(widthSpec, MeasureSpec.makeMeasureSpec(context.dp(if (whole) LESS_DP else MORE_DP), MeasureSpec.EXACTLY))
        }
        val next = when {
            !folds -> full
            whole -> full + context.dp(LESS_DP) - context.dp(16)
            else -> limit
        }
        target?.let { DynamicUiCardLayout.remember(it.id, MeasureSpec.getSize(widthSpec), next) }
        stretch.follow(next)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val current = item ?: return
        val top = current.topMarginPx
        live?.let { view ->
            val left = current.sideMarginPx
            val foot = top + stretch.height
            view.layout(left, top, left + view.measuredWidth, foot)
            if (more.isVisible) more.layout(left, foot - more.measuredHeight, left + more.measuredWidth, foot)
            return
        }
        val left = if (current.message.role == ChatRole.USER) width - current.sideMarginPx - card.measuredWidth else current.sideMarginPx
        card.layout(left, top, left + card.measuredWidth, top + card.measuredHeight)
    }

    // A hold anywhere on the card opens its menu under the finger, over whatever control is there.
    private var held = false
    private val hold = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onLongPress(event: MotionEvent) {
            val at = IntArray(2).also(::getLocationInWindow)
            val menu = ActionMenu(context)
            hostOf()?.actions(item)?.forEach { (label, action) -> menu.item(label) { action() } }
            if (menu.isEmpty) return
            held = true
            menu.show(this@DynamicUiChatRow, haptic = true, at = PointF(at[0] + event.x, at[1] + event.y))
        }
    })

    /** A control on the card took the finger, so holding it still is no hold on the card. */
    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
        if (disallow) hold.setIsLongpressEnabled(false)
        super.requestDisallowInterceptTouchEvent(disallow)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            held = false
            hold.setIsLongpressEnabled(true)
        }
        val handled = super.dispatchTouchEvent(event)
        if (live == null && target == null) return handled
        // After the children: what takes the finger says so on its way down.
        val taken = held
        hold.onTouchEvent(event)
        if (held && !taken) {
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        return true
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = held

    private companion object {
        /** About two thirds of a phone's page: more than that is asked for. */
        const val TALLEST_DP = 520
        const val FOLD_SPARE_DP = 80
        const val MORE_DP = 96
        const val LESS_DP = 48
    }
}
