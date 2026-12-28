package surf.comma.android.ui.widget

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.activity.BackEventCompat
import androidx.dynamicanimation.animation.FloatPropertyCompat
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.SurfaceSpec
import kotlin.math.max

/**
 * What the back gesture shows of a whole screen before it is let go: the screen shrinks by a tenth, rounds its corners
 * and leans away from the finger, as the system does with a window. Called off, it springs back from where it is.
 */
internal class BackPreview(private val page: View, private val moved: (Float) -> Unit = {}) {
    private val density = page.resources.displayMetrics.density
    private var amount = 0f
    private var edge = 1f
    private var provider: ViewOutlineProvider? = null
    private var clipped = false
    private val spring = DesignSpring(this, AMOUNT, SurfaceSpec.settle, 0.002f)

    /** How far along the preview is, from 0 to 1. */
    val shown: Float get() = amount

    fun progressed(event: BackEventCompat) {
        spring.cancel()
        edge = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        set(SurfaceSpec.backProgress(event.progress))
    }

    fun cancelled() = spring.animateTo(0f)

    /** The screen as it was, at once: it is leaving another way, or has left. */
    fun clear() {
        spring.cancel()
        set(0f)
    }

    /** How far the screen has leaned, in px; a slide that takes it off starts there. */
    val lean: Float get() = edge * amount * max(0f, page.width / 20f - SurfaceSpec.BACK_MARGIN_DP * density)

    private fun set(value: Float) {
        amount = value
        val scale = 1f - (1f - SurfaceSpec.BACK_SCALE) * value
        page.scaleX = scale
        page.scaleY = scale
        if (value > 0f) clip() else unclip()
        page.invalidateOutline()
        moved(value)
    }

    private fun clip() {
        if (provider != null) return
        provider = page.outlineProvider ?: ViewOutlineProvider.BACKGROUND
        clipped = page.clipToOutline
        page.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, SurfaceSpec.BACK_RADIUS_DP * density * amount.coerceIn(0f, 1f))
        }
        page.clipToOutline = true
    }

    private fun unclip() {
        page.outlineProvider = provider ?: return
        page.clipToOutline = clipped
        provider = null
    }

    private companion object {
        val AMOUNT = object : FloatPropertyCompat<BackPreview>("backPreview") {
            override fun getValue(preview: BackPreview) = preview.amount
            override fun setValue(preview: BackPreview, value: Float) = preview.set(value)
        }
    }
}
