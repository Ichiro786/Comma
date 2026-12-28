package surf.comma.android.ui.widget

import android.animation.ValueAnimator
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import androidx.dynamicanimation.animation.FloatPropertyCompat
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.SurfaceSpec
import kotlin.math.min
import kotlin.math.roundToInt

/** The menu's shape on its way between [start] and [end], with each axis at its own point of the way. */
internal fun glassMorphRect(start: RectF, end: RectF, wide: Float, tall: Float, out: RectF) {
    out.set(
        start.left + (end.left - start.left) * wide,
        start.top + (end.top - start.top) * tall,
        start.right + (end.right - start.right) * wide,
        start.bottom + (end.bottom - start.bottom) * tall,
    )
}

/**
 * A glass control turning into its menu, on the shared surface's springs. Opening, the control's own shape grows into
 * the card, its height a little ahead of its width, while the rows sharpen from larger than the shape that clips them.
 * Closing, the card goes back into the control the same way, its rows with it until there is no room for them. The card
 * [list] keeps its final layout: this moves the clip on [rows] and the glass, in the card's own coordinates. The glass
 * draws the shadow from the same shape in the same frame, wider as the shape grows: an elevation shadow lags it and steps.
 */
internal class GlassMenuMorph(
    private val list: View,
    private val rows: View,
    private val anchor: View,
    private val backdrop: GlassBackdrop,
    private val start: RectF,
    private val end: RectF,
    private val radius: Float,
) : ViewOutlineProvider() {
    private val density = list.resources.displayMetrics.density
    private val shown = anchor.alpha
    private val shape = RectF()
    private var wide = 0f
    private var tall = 0f
    private var corner = 0f
    private var lastRowsBlur = 0f
    private var dirty = false
    private var listening = false
    private var closed: (() -> Unit)? = null
    private val openWide = DesignSpring(this, WIDE, OPEN_WIDE, THRESHOLD)
    private val openTall = DesignSpring(this, TALL, OPEN_TALL, THRESHOLD)
    private val closeWide = DesignSpring(this, WIDE, CLOSE_WIDE, THRESHOLD)
    private val closeTall = DesignSpring(this, TALL, CLOSE_TALL, THRESHOLD)
    /** Coalesces WIDE and TALL spring ticks that land in the same frame into a single update(). */
    private val flush = ViewTreeObserver.OnPreDrawListener {
        if (dirty) {
            dirty = false
            update()
        }
        true
    }
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = detachFlush()
    }

    /** Waits for the frame that first draws the glass: a spring runs on the clock, and would jump it. */
    fun open() {
        anchor.alpha = 0f
        attachFlush()
        update()
        var begun = false
        val begin = Runnable {
            if (!begun && closed == null) {
                openTall.animateTo(1f)
                openWide.animateTo(1f)
            }
            begun = true
        }
        list.viewTreeObserver.registerFrameCommitCallback(begin)
        // A window that is not drawing yet commits no frame, and the menu must not wait for ever.
        list.postDelayed(begin, BEGIN_WITHIN_MS)
    }

    private fun attachFlush() {
        if (listening) return
        listening = true
        list.viewTreeObserver.addOnPreDrawListener(flush)
        list.addOnAttachStateChangeListener(detach)
    }

    private fun detachFlush() {
        if (!listening) return
        listening = false
        dirty = false
        list.viewTreeObserver.removeOnPreDrawListener(flush)
        list.removeOnAttachStateChangeListener(detach)
    }

    private fun scheduleUpdate() {
        if (!listening || !ValueAnimator.areAnimatorsEnabled() || !list.isAttachedToWindow) {
            dirty = false
            update()
            return
        }
        if (!dirty) {
            dirty = true
            list.invalidate()
        }
    }

    /** Whether this morph currently hides and restores [view]. */
    fun owns(view: View): Boolean = anchor === view

    /** Immediately stops any running open/close springs and restores [anchor]'s original alpha. */
    fun cancelAndRestore() {
        closed = NOTHING
        openWide.cancel()
        openTall.cancel()
        closeWide.cancel()
        closeTall.cancel()
        detachFlush()
        anchor.alpha = shown
    }

    /** Back into the control, from wherever the shape has got to. */
    fun close(done: () -> Unit) {
        closed = done
        openWide.cancel()
        openTall.cancel()
        // Closed before its first frame, it never left the control and no spring would say it is back.
        if (wide <= THRESHOLD && tall <= THRESHOLD) return finish()
        closeWide.animateTo(0f)
        closeTall.animateTo(0f)
    }

    /** The clip on the rows, which are themselves scaled: it is drawn back to the shape's size. */
    override fun getOutline(view: View, outline: Outline) {
        val scale = rows.scaleX
        val x = view.width / 2f
        val y = view.height / 2f
        outline.setRoundRect(
            (x + (shape.left - x) / scale).roundToInt(),
            (y + (shape.top - y) / scale).roundToInt(),
            (x + (shape.right - x) / scale).roundToInt(),
            (y + (shape.bottom - y) / scale).roundToInt(),
            corner / scale,
        )
    }

    private fun update() {
        glassMorphRect(start, end, wide, tall, shape)
        val away = wide.coerceIn(0f, 1f)
        val closing = closed != null
        val round = min(shape.width(), shape.height()) / 2f
        corner = min(round + (radius - round) * away, round)
        backdrop.setShape(shape, corner)
        val rise = if (closing) (away - ROWS_GONE) / (1f - ROWS_GONE) else (away - ROWS_FROM) / (1f - ROWS_FROM)
        rows.alpha = rise.coerceIn(0f, 1f)
        // Past 1 the width overshoots, and the rows ride the bounce with it.
        rows.scaleX = (1f + ROWS_GROWTH * (1f - wide)).coerceAtLeast(0.5f)
        rows.scaleY = rows.scaleX
        rows.invalidateOutline()
        // In steps the eye does not see, and none for rows that do not show: each is a new layer.
        val left = if (rows.alpha > 0f) BLUR_DP * density * (1f - away) else 0f
        val effectiveBlur = (left / BLUR_STEP_PX).toInt() * BLUR_STEP_PX
        if (effectiveBlur != lastRowsBlur) {
            lastRowsBlur = effectiveBlur
            rows.setRenderEffect(if (effectiveBlur >= 1f) RenderEffect.createBlurEffect(effectiveBlur, effectiveBlur, Shader.TileMode.DECAL) else null)
        }
        if (closing) {
            val back = (1f - tall / HANDOVER).coerceIn(0f, 1f)
            list.alpha = 1f - back
            anchor.alpha = shown * back
            if (tall <= THRESHOLD && wide <= THRESHOLD) finish()
        }
    }

    private fun finish() {
        val done = closed ?: return
        closed = NOTHING
        closeWide.cancel()
        closeTall.cancel()
        detachFlush()
        anchor.alpha = shown
        done()
    }

    private companion object {
        val NOTHING = {}
        const val THRESHOLD = 0.002f
        const val BLUR_DP = 8f
        const val BLUR_STEP_PX = 3f
        const val ROWS_FROM = 0.15f
        const val ROWS_GONE = 0.3f
        const val ROWS_GROWTH = 0.3f
        const val BEGIN_WITHIN_MS = 40L

        /** How much of the height is left when the control takes over from the glass. */
        const val HANDOVER = 0.2f
        // Height ahead of width, both a little past their end: the drop stretches, then settles (docs/DESIGN.md §9.1).
        val OPEN_TALL = SurfaceSpec.openAlong
        val OPEN_WIDE = SurfaceSpec.openAcross
        // Its width a little ahead going back, so it is the opening seen in reverse.
        val CLOSE_WIDE = DesignMotion.SpringToken(900f, 1f)
        val CLOSE_TALL = DesignMotion.SpringToken(760f, 1f)
        val WIDE = object : FloatPropertyCompat<GlassMenuMorph>("glassMenuWide") {
            override fun getValue(morph: GlassMenuMorph) = morph.wide
            override fun setValue(morph: GlassMenuMorph, value: Float) {
                morph.wide = value
                morph.scheduleUpdate()
            }
        }
        val TALL = object : FloatPropertyCompat<GlassMenuMorph>("glassMenuTall") {
            override fun getValue(morph: GlassMenuMorph) = morph.tall
            override fun setValue(morph: GlassMenuMorph, value: Float) {
                morph.tall = value
                morph.scheduleUpdate()
            }
        }
    }
}
