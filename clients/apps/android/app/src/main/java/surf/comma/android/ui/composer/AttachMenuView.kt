package surf.comma.android.ui.composer

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import surf.comma.android.R
import surf.comma.android.performance.FrameScene
import surf.comma.android.ui.kit.selectionTick
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.widget.GlassBackdrop
import surf.comma.android.ui.widget.GlassPage
import surf.comma.android.ui.widget.GlassMenuMorph
import surf.comma.android.ui.widget.LiquidGlass
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The menu "+" opens: a rounded card of rows (camera, photos, files, and the model where the chat has one), each an icon and a
 * label, floating just above the composer's leading edge. The view itself is a full-size
 * transparent layer, so a tap anywhere outside the card closes the menu; the keyboard, if up,
 * stays where it is and nothing underneath moves.
 *
 * With the glass on, "+" itself opens into the card, on the composer's glass over the whole window, and draws back
 * into it. A finger that holds "+" can slide straight on to a row and let go there.
 *
 * With no attachment slot left the rows are disabled and a line above them says so.
 */
internal class AttachMenuView(
    context: Context,
    private val style: ComposerStyle,
    private val onEntry: (AttachEntry) -> Unit,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {

    private val header = TextView(context)
    val card = FrameLayout(context)
    private val body = LinearLayout(context)
    private val rows = LinkedHashMap<AttachEntry, View>()
    private val cardScaleX = DesignSpring(card, DynamicAnimation.SCALE_X, DesignMotion.springScale)
    private val cardScaleY = DesignSpring(card, DynamicAnimation.SCALE_Y, DesignMotion.springScale)
    private val radius = resources.getDimension(R.dimen.radius_5xl)
    /** The page the layer belongs to while it is over the whole window. */
    private var home: ViewGroup? = null
    private var morph: GlassMenuMorph? = null
    private var slidOver: AttachEntry? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var onCard = false
    private var sliding = false
    var state: AttachMenuState? = null
        private set
    var shown: Boolean = false
        private set

    init {
        visibility = GONE
        isClickable = true
        setOnClickListener { onDismiss() }
        header.apply {
            setTextColor(style.textTertiary)
            style.applyText(this, DesignTypography.Level.SMALL)
            setPadding(style.dp(ROW_START_DP), style.dp(8), style.dp(ROW_START_DP), style.dp(4))
            visibility = GONE
        }
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(0, style.dp(CARD_PADDING_DP), 0, style.dp(CARD_PADDING_DP))
        card.apply {
            plain()
            isClickable = true // taps between rows must not reach the dismiss layer
            // It grows out of its bottom-leading corner, where "+" is.
            pivotX = 0f
            addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ -> v.pivotY = (bottom - top).toFloat() }
        }
        card.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(header, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        AttachEntry.entries.forEach { entry ->
            val row = row(entry)
            rows[entry] = row
            body.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(ROW_HEIGHT_DP)))
        }
        addView(card, LayoutParams(style.dp(CARD_WIDTH_DP), LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
    }

    /** The card of a window without the glass. */
    private fun plain() = card.run {
        background = GradientDrawable().apply {
            setColor(style.bgPrimary)
            cornerRadius = radius
            setStroke(1, style.borderPrimary) // DESIGN §4: hairlines are one physical pixel
        }
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        elevation = style.dp(ELEVATION_DP.toFloat())
    }

    /**
     * Moves the layer over the whole window, where the glass can see the page, and grows the card out of [plus].
     * False when the glass is off or the card has no room there: it opens over its page as ever.
     */
    private fun raise(plus: View): Boolean {
        val root = plus.rootView as? ViewGroup ?: return false
        val page = parent as? ViewGroup ?: return false
        if (!LiquidGlass.enabled || !plus.isHardwareAccelerated || root === page) return false
        val at = IntArray(2).also(plus::getLocationInWindow)
        // A press may still be bouncing, so the control's own size, about its centre.
        val centreX = at[0] + plus.width * plus.scaleX / 2f
        val centreY = at[1] + plus.height * plus.scaleY / 2f
        val rest = RectF(centreX - plus.width / 2f, centreY - plus.height / 2f, centreX + plus.width / 2f, centreY + plus.height / 2f)
        val width = style.dp(CARD_WIDTH_DP)
        body.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val height = body.measuredHeight
        val bounds = RectF(rest.left, rest.bottom - height, rest.left + width, rest.bottom)
        if (!RectF(0f, 0f, root.width.toFloat(), root.height.toFloat()).contains(bounds)) return false
        home = page
        page.removeView(this)
        val glass = GlassBackdrop(context, GlassPage.of(root), bounds, radius, shadow = true)
        card.background = glass
        // The glass draws its own shadow past the card, so only the rows are clipped.
        card.clipToOutline = false
        card.elevation = 0f
        card.alpha = 1f
        card.scaleX = 1f
        card.scaleY = 1f
        card.translationY = 0f
        card.layoutParams = LayoutParams(width, height, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = bounds.left.roundToInt()
            topMargin = bounds.top.roundToInt()
        }
        val whole = RectF(0f, 0f, bounds.width(), bounds.height())
        val start = RectF(rest).apply { offset(-bounds.left, -bounds.top) }
        morph = GlassMenuMorph(card, body, plus, glass, start, whole, radius).also {
            body.outlineProvider = it
            body.clipToOutline = true
        }
        root.addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        visibility = VISIBLE
        morph?.open()
        return true
    }

    /** Back into its page, hidden, with the plain card. */
    private val scene = FrameScene.Cover(FrameScene.PLUS_MENU)

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        scene.set(isVisible)
    }

    private fun lower() {
        val page = home ?: return
        home = null
        morph = null
        visibility = GONE
        (parent as? ViewGroup)?.removeView(this)
        body.clipToOutline = false
        body.outlineProvider = null
        body.alpha = 1f
        body.scaleX = 1f
        body.scaleY = 1f
        body.setRenderEffect(null)
        plain()
        card.scaleX = 1f
        card.scaleY = 1f
        card.layoutParams = LayoutParams(style.dp(CARD_WIDTH_DP), LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
        page.addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Ends at once, with no motion: its composer is going. */
    fun drop() {
        shown = false
        morph?.cancelAndRestore()
        visibility = GONE
        // The window may be taking its views apart around this one.
        (parent as? ViewGroup)?.post { if (!shown) lower() }
    }

    /** Follows the back gesture: the card gives way towards "+". */
    fun followBack(progress: Float) {
        cardScaleX.cancel()
        cardScaleY.cancel()
        val scale = 1f - BACK_SHRINK * progress
        card.scaleX = scale
        card.scaleY = scale
    }

    fun cancelBack() {
        cardScaleX.animateTo(1f)
        cardScaleY.animateTo(1f)
    }

    /** The row under a sliding finger is the pressed one, with a tick as it changes. */
    fun slide(rawX: Float, rawY: Float) {
        val over = if (shown) rows.entries.firstOrNull { (_, row) -> row.isEnabled && row.visibility == VISIBLE && row.holds(rawX, rawY) } else null
        if (over?.key == slidOver) return
        slidOver?.let { rows[it]?.isPressed = false }
        slidOver = over?.key
        over?.value?.isPressed = true
        if (over != null) selectionTick()
    }

    /** The finger let go: chooses the row under it. False when there is none, which leaves the menu open. */
    fun release(): Boolean {
        val entry = slidOver ?: return false
        slidOver = null
        rows[entry]?.isPressed = false
        onEntry(entry)
        return true
    }

    private fun View.holds(rawX: Float, rawY: Float): Boolean {
        val at = IntArray(2).also(::getLocationOnScreen)
        return rawX >= at[0] && rawX < at[0] + width * scaleX && rawY >= at[1] && rawY < at[1] + height * scaleY
    }

    // A finger already on the card may move to another row before it lets go.
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.rawY
                sliding = false
                onCard = card.holds(event.rawX, event.rawY)
            }
            MotionEvent.ACTION_MOVE -> if (onCard && abs(event.rawY - downY) > slop) sliding = true
        }
        return sliding
    }

    @SuppressLint("ClickableViewAccessibility") // A tap outside the card is still the click.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!sliding) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> slide(event.rawX, event.rawY)
            MotionEvent.ACTION_UP -> { slide(event.rawX, event.rawY); release(); sliding = false }
            MotionEvent.ACTION_CANCEL -> { slide(-1f, -1f); sliding = false }
        }
        return true
    }

    /** Keeps the card just above a composer [composerHeight] tall and lifted by [lift], at [leading]. */
    fun follow(composerHeight: Int, lift: Float, leading: Int) {
        if (home != null) return // over the window, it stays where it opened
        val lp = card.layoutParams as LayoutParams
        val bottom = composerHeight + style.dp(GAP_DP)
        if (lp.bottomMargin != bottom || lp.marginStart != leading) {
            lp.bottomMargin = bottom
            lp.marginStart = leading
            card.layoutParams = lp
        }
        card.translationY = -lift
    }

    fun bind(value: AttachMenuState) {
        if (state == value) return
        state = value
        header.visibility = if (value.full) VISIBLE else GONE
        header.text = resources.getQuantityString(R.plurals.composer_attach_full, value.max, value.max)
        rows.forEach { (entry, row) ->
            row.visibility = if (entry in value.entries) VISIBLE else GONE
            val enabled = value.enabled(entry)
            row.isEnabled = enabled
            row.alpha = if (enabled) 1f else DISABLED_ALPHA
        }
    }

    /** Grows out of [plus] on the glass; without it, from the "+" corner on [DesignMotion.springScale] as it fades in. */
    fun show(plus: View? = null) {
        if (shown) return
        morph?.cancelAndRestore()
        lower()
        shown = true
        if (plus != null && raise(plus)) return
        card.animate().cancel()
        visibility = VISIBLE
        if (!ComposerStyle.motionEnabled) {
            cardScaleX.cancel()
            cardScaleY.cancel()
            card.scaleX = 1f
            card.scaleY = 1f
            card.alpha = 1f
            return
        }
        card.scaleX = ENTER_SCALE
        card.scaleY = ENTER_SCALE
        card.alpha = 0f
        cardScaleX.animateTo(1f)
        cardScaleY.animateTo(1f)
        card.animate().alpha(1f)
            .setDuration(DesignMotion.durationMillis(DesignMotion.menuEnter))
            .setInterpolator(DesignMotion.smoothOut)
            .start()
    }

    /** Fades out in place; the scale is left alone so the card does not shrink as it goes. */
    fun hide() {
        if (!shown) return
        shown = false
        slide(-1f, -1f)
        card.animate().cancel()
        val shape = morph
        if (shape != null) {
            shape.close { if (!shown) lower() }
            return
        }
        if (!ComposerStyle.motionEnabled) {
            visibility = GONE
            return
        }
        card.animate().alpha(0f)
            .setDuration(DesignMotion.durationMillis(DesignMotion.menuExit))
            .setInterpolator(DesignMotion.softInOut)
            .withEndAction { if (!shown) visibility = GONE }
            .start()
    }

    private fun row(entry: AttachEntry) = PressableTile(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(style.dp(ROW_START_DP), 0, style.dp(ROW_START_DP), 0)
        background = RippleDrawable(ColorStateList.valueOf(0x14000000), null, GradientDrawable().apply {
            setColor(0xFF000000.toInt())
        })
        isClickable = true
        isFocusable = true
        val (icon, label) = when (entry) {
            AttachEntry.CAMERA -> R.drawable.ic_composer_camera to R.string.composer_attach_camera
            AttachEntry.PHOTOS -> R.drawable.ic_composer_photo to R.string.composer_attach_photos
            AttachEntry.FILES -> R.drawable.ic_composer_file to R.string.composer_attach_files
            AttachEntry.MODEL -> R.drawable.ic_settings_sparkles to R.string.composer_attach_model
        }
        contentDescription = context.getString(label)
        setOnClickListener { if (isEnabled) onEntry(entry) }
        // Each icon sits on a soft round chip.
        addView(ImageView(context).apply {
            setImageResource(icon)
            setColorFilter(style.fgPrimary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val inset = style.dp((CHIP_DP - ICON_DP) / 2)
            setPadding(inset, inset, inset, inset)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(style.bgQuaternary)
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(style.dp(CHIP_DP), style.dp(CHIP_DP)))
        addView(TextView(context).apply {
            setText(label)
            setTextColor(style.textPrimary)
            style.applyText(this, DesignTypography.Level.LARGE)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = style.dp(LABEL_GAP_DP)
        })
    }

    private companion object {
        const val CARD_WIDTH_DP = 264
        const val CARD_PADDING_DP = 10
        const val ROW_HEIGHT_DP = 64
        const val ROW_START_DP = 22
        const val CHIP_DP = 40
        const val ICON_DP = 20
        const val LABEL_GAP_DP = 16
        const val ELEVATION_DP = 12
        const val GAP_DP = 4
        const val BACK_SHRINK = 0.12f
        const val ENTER_SCALE = 0.5f
        const val DISABLED_ALPHA = 0.4f
    }
}
