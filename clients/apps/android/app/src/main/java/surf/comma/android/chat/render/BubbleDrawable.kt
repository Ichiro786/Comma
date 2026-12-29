package surf.comma.android.chat.render

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** A message's bubble with its tail, behind a plain view: the chat draws its own in one pass. */
internal class BubbleDrawable(fill: Int, private val right: Boolean, private val density: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val path = Path()
    private val scratch = Path()
    private val body = RectF()

    override fun draw(canvas: Canvas) {
        val radius = BubbleTail.RADIUS_DP * density
        val w = bounds.width().toFloat()
        val h = (bounds.height() - BubbleTail.DEPTH_DP * density).coerceAtLeast(radius)
        if (w <= 0f || h <= 0f) return
        body.set(0f, 0f, w, h)
        BubbleTail.outline(path, scratch, body, radius, right, density)
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
