package surf.comma.android.ui.widget

import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import surf.comma.android.R
import surf.comma.android.ui.theme.SurfaceSpec

/**
 * The surface of everything the agent puts in the chat: its cards, questions and requests. It is the shared material
 * without a live picture of the page behind it, which a scrolling list could not afford: the card's own fill, lit along
 * its edges as the glass is. A tone colours the light at its top, so a card that failed is known before it is read.
 */
internal object AgentCardSurface {
    private const val WASH = 0x24

    fun on(view: View, tone: Int? = null) {
        val radius = SurfaceSpec.CARD_RADIUS_DP * view.resources.displayMetrics.density
        val fill = view.context.getColor(R.color.token_bg_secondary)
        view.background = GradientDrawable().apply {
            cornerRadius = radius
            if (tone == null) setColor(fill) else {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(ColorUtils.compositeColors(ColorUtils.setAlphaComponent(tone, WASH), fill), fill)
            }
        }
        view.litSurface(radius)
    }
}
