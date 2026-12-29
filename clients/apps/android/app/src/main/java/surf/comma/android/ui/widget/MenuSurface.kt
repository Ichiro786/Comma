package surf.comma.android.ui.widget

import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupWindow
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.dpf
import surf.comma.android.ui.theme.SurfaceSpec

/**
 * A menu's [card] at [place] in [anchor]'s window, on the shared surface: over the page on its glass, or in a popup
 * on the solid one. It stretches out of the anchor and goes back into it, and back takes it along.
 */
internal class MenuSurface(
    private val anchor: View,
    private val card: View,
    private val place: RectF,
    /** The card's height: its content's, or a fixed one for a card whose content scrolls. */
    height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
) {
    private val context = anchor.context
    private val radius = context.dpf(SurfaceSpec.MENU_RADIUS_DP)
    // A popup window clips what it draws, so the frame leaves room for the card's whole shadow; it falls further below
    // the card than above or beside it.
    private val side = context.dp(SHADOW_SIDE_DP)
    private val top = context.dp(SHADOW_TOP_DP)
    // Inside the frame's `apply` below, `top` was the frame's own, zero: menus sit that much above their place, and a
    // short one keeps that look. A card as tall as the room beside its anchor must sit where it is put.
    private val above = if (height == ViewGroup.LayoutParams.WRAP_CONTENT) 0 else top
    private val frame = FrameLayout(context).apply {
        setPadding(side, above, side, context.dp(SHADOW_BOTTOM_DP))
        clipChildren = false
        clipToPadding = false
        // A tap in the shadow room is a tap outside the card.
        setOnClickListener { dismiss() }
    }
    private val motion = SurfaceMotion(card, SurfaceSpec.MENU_ENTER_SCALE)
    private var popup: PopupWindow? = null

    /** The layer the menu lies in while the glass is on, or null. */
    val layer: GlassMenuLayer? = GlassMenuLayer.over(anchor, place)

    init {
        card.solidSurface(radius)
        card.isClickable = true
        card.elevation = context.dpf(ELEVATION_DP)
        frame.addView(card, FrameLayout.LayoutParams(place.width().toInt(), height))
    }

    /** On screen, for a menu that then moves by itself. */
    fun put() {
        val x = place.left.toInt() - side
        val y = place.top.toInt() - top
        if (layer != null) return layer.show(frame, x, y)
        popup = PopupWindow(frame, place.width().toInt() + side * 2, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            animationStyle = 0
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 0f
            // Only the transparent shadow room may pass the screen edge; the card itself is kept on screen.
            isClippingEnabled = false
            showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        }
    }

    /** Opens out of ([fromX], [fromY]) in the window: what was pressed. */
    fun open(fromX: Float, fromY: Float) {
        card.alpha = 0f
        layer?.let {
            card.background = it.backdrop(place, radius)
            it.motion = motion
        }
        put()
        motion.open((fromX - place.left).coerceIn(0f, place.width()), (fromY - place.top).coerceIn(0f, place.height()))
    }

    fun dismiss() {
        // The popup goes only once its card has gone back into the anchor.
        layer?.dismiss() ?: popup?.let { window -> motion.close(done = window::dismiss) }
    }

    private companion object {
        const val SHADOW_SIDE_DP = 28
        const val SHADOW_TOP_DP = 20
        const val SHADOW_BOTTOM_DP = 40
        const val ELEVATION_DP = 16f
    }
}
