package surf.comma.android.chat.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import surf.comma.android.R

/** Draws a reaction over a bubble's foot: the emoji in a pill, ringed by the page so it reads apart from the bubble. */
internal class ReactionChip(context: Context) {
    private val density = context.resources.displayMetrics.density
    private val page = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.token_bg_primary) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.token_bg_tertiary) }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = EMOJI_DP * density
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.token_text_primary)
    }
    private val bounds = RectF()

    fun draw(canvas: Canvas, chip: PreparedReaction, left: Float) {
        bounds.set(left, chip.topPx.toFloat(), left + chip.widthPx, (chip.topPx + chip.heightPx).toFloat())
        val radius = bounds.height() / 2f
        canvas.drawRoundRect(bounds, radius, radius, page)
        val ring = RING_DP * density
        bounds.inset(ring, ring)
        canvas.drawRoundRect(bounds, radius - ring, radius - ring, fill)
        val metrics = glyph.fontMetrics
        canvas.drawText(chip.emoji, bounds.centerX(), bounds.centerY() - (metrics.ascent + metrics.descent) / 2f, glyph)
    }

    private companion object {
        // Sized with the chip, which does not grow with the text size.
        const val EMOJI_DP = 14f
        const val RING_DP = 2f
    }
}
