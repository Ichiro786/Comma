package surf.comma.android.ui.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Rect
import android.graphics.Shader
import android.view.PixelCopy
import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import surf.comma.android.ui.Background
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The page as a panel's glass shows it: one small copy of the window, taken as the panel opens, blurred and toned once
 * off the main thread. Every panel of that opening draws from it, so what goes on playing under a panel costs its
 * frames nothing. Take it before the panel is in the window, or the panel is in the picture.
 */
internal class GlassPage private constructor(private val sheet: GlassSheet) {
    /** The toned page at one part in [scale] of the window; null until it is ready, or where the window cannot be read. */
    var picture: Shader? = null
        private set
    private var bitmap: Bitmap? = null
    private val waiting = ArrayList<() -> Unit>()

    /** Runs [then] on the main thread when the picture comes; at once when it is here. */
    fun whenReady(then: () -> Unit) {
        if (picture != null) then() else waiting += then
    }

    private fun ready(toned: Bitmap) {
        bitmap = toned
        picture = BitmapShader(toned, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
        waiting.forEach { it() }
        waiting.clear()
    }

    private fun take(view: View) {
        val width = view.rootView.width
        val height = view.rootView.height
        if (width <= 0 || height <= 0 || !view.isAttachedToWindow || !view.isHardwareAccelerated) return
        val density = view.resources.displayMetrics.density
        val small = Bitmap.createBitmap(max(1, width / COPY), max(1, height / COPY), Bitmap.Config.ARGB_8888)
        val request = PixelCopy.Request.Builder.ofWindow(view).setSourceRect(Rect(0, 0, width, height)).setDestinationBitmap(small).build()
        PixelCopy.request(request, Background.compute.asExecutor()) { result ->
            if (result.status != PixelCopy.SUCCESS) return@request
            val toned = toned(small, density / SCALE)
            // Its upload to the GPU starts now, not in the frame that first draws it.
            toned.prepareToDraw()
            work.launch(Dispatchers.Main.immediate) { ready(toned) }
        }
    }

    /** [copy] halved once more, then blurred and toned as [GlassSheet] does a wide panel; [density] is in the result's px. */
    private fun toned(copy: Bitmap, density: Float): Bitmap {
        val page = GlassPlanes.halved(copy)
        val panel = page.blurred(GlassOptics.PANEL_SIGMA_DP * density)
        val fill = page.blurred(GlassOptics.FILL_SIGMA_DP * density)
        val glow = fill.blurred(GLOW_SIGMA_DP * density)
        val pixels = IntArray(page.width * page.height)
        val under = FloatArray(3)
        val wide = FloatArray(3)
        val far = FloatArray(3)
        for (index in pixels.indices) {
            for (channel in 0..2) {
                under[channel] = panel.planes[channel][index]
                wide[channel] = fill.planes[channel][index]
                far[channel] = glow.planes[channel][index]
            }
            pixels[index] = sheet.panelColor(under, wide, far)
        }
        return Bitmap.createBitmap(pixels, page.width, page.height, Bitmap.Config.ARGB_8888)
    }

    companion object {
        /** The window is read at one part in this many, and halved again once its pixels are here. */
        private const val COPY = 4
        const val SCALE = COPY * 2
        private const val GLOW_SIGMA_DP = 90f
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /** The window [view] is in, as it is on screen now. */
        fun of(view: View): GlassPage = GlassPage(GlassSheet(view.context).apply { veiled(view.context) }).also { it.take(view) }
    }
}

/** A small picture as three planes of 0 to 1. */
internal class GlassPlanes(val width: Int, val height: Int, val planes: Array<FloatArray>) {
    /** Blurred by a Gaussian about [sigma] px wide: three passes of a box each way, its edges carried on past them. */
    fun blurred(sigma: Float): GlassPlanes {
        // Three boxes 2r + 1 wide have the variance r(r + 1).
        val radius = ((sqrt(1f + 4f * sigma * sigma) - 1f) / 2f).roundToInt()
        if (radius < 1) return this
        val scratch = FloatArray(width * height)
        return GlassPlanes(width, height, Array(planes.size) { plane ->
            val out = planes[plane].copyOf()
            repeat(PASSES) {
                box(out, scratch, width, height, 1, width, radius)
                box(scratch, out, height, width, width, 1, radius)
            }
            out
        })
    }

    companion object {
        private const val PASSES = 3

        /** A running mean of 2 [radius] + 1 along [lines] lines of [length], [step] apart along each and [next] between them. */
        private fun box(from: FloatArray, to: FloatArray, length: Int, lines: Int, step: Int, next: Int, radius: Int) {
            val share = 1f / (2 * radius + 1)
            for (line in 0 until lines) {
                val start = line * next
                val end = start + (length - 1) * step
                var sum = from[start] * (radius + 1)
                for (index in 1..radius) sum += from[start + min(index, length - 1) * step]
                for (index in 0 until length) {
                    to[start + index * step] = sum * share
                    sum += from[min(start + (index + radius + 1) * step, end)] - from[max(start + (index - radius) * step, start)]
                }
            }
        }

        fun halved(source: Bitmap): GlassPlanes {
            val across = source.width
            val down = source.height
            val pixels = IntArray(across * down).also { source.getPixels(it, 0, across, 0, 0, across, down) }
            val width = (across + 1) / 2
            val height = (down + 1) / 2
            val planes = Array(3) { FloatArray(width * height) }
            for (y in 0 until height) for (x in 0 until width) {
                val left = x * 2
                val right = min(left + 1, across - 1)
                val top = y * 2 * across
                val bottom = min(y * 2 + 1, down - 1) * across
                for (channel in 0..2) {
                    val shift = 16 - channel * 8
                    planes[channel][y * width + x] = ((pixels[top + left] shr shift and 0xFF) + (pixels[top + right] shr shift and 0xFF) +
                        (pixels[bottom + left] shr shift and 0xFF) + (pixels[bottom + right] shr shift and 0xFF)) / 1020f
                }
            }
            return GlassPlanes(width, height, planes)
        }
    }
}
