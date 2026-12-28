package surf.comma.android.ui.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.ColorInt
import surf.comma.android.R
import surf.comma.android.ui.kit.rounded
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.SurfaceSpec
import androidx.dynamicanimation.animation.FloatPropertyCompat
import kotlin.math.min

/**
 * The light on a floating surface, drawn over its content: a sharp line along the top edge that fades down the sides,
 * a soft one along the bottom, and a glow under a finger. It is the same on glass and on the solid surface that
 * stands in for it, so the two read as one material. It needs no picture of the page and costs two strokes a frame.
 */
internal class SurfaceLight(context: Context, private val radius: Float, private val bottomCorners: Boolean = true) : Drawable() {
    private val density = context.resources.displayMetrics.density
    @ColorInt private val top = context.getColor(R.color.token_surface_edge_top)
    @ColorInt private val side = context.getColor(R.color.token_surface_edge_side)
    @ColorInt private val foot = context.getColor(R.color.token_surface_edge_bottom)
    @ColorInt private val glow = context.getColor(R.color.token_surface_glow)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = SurfaceSpec.EDGE_LINE_DP * density
    }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, SurfaceSpec.TOUCH_GLOW_RADIUS_DP * density, glow, glow and 0xFFFFFF, Shader.TileMode.CLAMP)
    }
    private val place = Matrix()
    private val path = Path()
    private val box = RectF()
    private var touchX = 0f
    private var touchY = 0f
    private var amount = 0f
    private val fade = DesignSpring(this, AMOUNT, SurfaceSpec.openAcross, 0.01f)

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val inset = line.strokeWidth / 2f
        // A sheet's foot is past the screen: its sides run out with no corner and no line there.
        box.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom + if (bottomCorners) -inset else radius * 2)
        val round = min(radius, min(box.width(), box.height()) / 2f)
        path.rewind()
        path.addRoundRect(box, round, round, Path.Direction.CW)
        val height = bounds.height().toFloat().coerceAtLeast(1f)
        val run = min(SurfaceSpec.EDGE_FADE_SHARE, SurfaceSpec.EDGE_FADE_MAX_DP * density / height)
        line.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            intArrayOf(top, side, side, if (bottomCorners) foot else side), floatArrayOf(0f, run, 1f - run, 1f), Shader.TileMode.CLAMP)
    }

    /** Lights the glass under the finger while it is down. */
    fun follow(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touchX = event.x; touchY = event.y; fade.animateTo(1f) }
            MotionEvent.ACTION_MOVE -> { touchX = event.x; touchY = event.y; invalidateSelf() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fade.animateTo(0f)
        }
    }

    override fun draw(canvas: Canvas) {
        if (amount > 0f) {
            place.setTranslate(touchX, touchY)
            light.shader.setLocalMatrix(place)
            light.alpha = (amount.coerceIn(0f, 1f) * 255).toInt()
            canvas.drawPath(path, light)
        }
        canvas.drawPath(path, line)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val AMOUNT = object : FloatPropertyCompat<SurfaceLight>("surfaceGlow") {
            override fun getValue(light: SurfaceLight) = light.amount
            override fun setValue(light: SurfaceLight, value: Float) {
                light.amount = value
                light.invalidateSelf()
            }
        }
    }
}

/** Clips to a card of [radius]; a sheet's foot runs off the screen with no corner. */
internal fun View.clipToSurface(radius: Float, bottomCorners: Boolean = true) {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) =
            outline.setRoundRect(0, 0, view.width, view.height + if (bottomCorners) 0 else radius.toInt(), radius)
    }
    clipToOutline = true
}

/**
 * The solid surface: what every floating thing is while the glass is off or cannot see the page. In the dark it is as
 * black as the page, and the light on its edge is what lifts it off.
 */
internal fun View.solidSurface(radius: Float, bottomCorners: Boolean = true): SurfaceLight {
    background = rounded(context.getColor(R.color.token_surface_solid), 0f).apply {
        cornerRadii = floatArrayOf(radius, radius, radius, radius).let { it + if (bottomCorners) it else FloatArray(4) }
    }
    return litSurface(radius, bottomCorners)
}

/** The light alone, for a surface that has its glass already. */
@SuppressLint("ClickableViewAccessibility")
internal fun View.litSurface(radius: Float, bottomCorners: Boolean = true): SurfaceLight {
    clipToSurface(radius, bottomCorners)
    return SurfaceLight(context, radius, bottomCorners).also { foreground = it }
}

/** A clear colour with [color]'s channels, so a fade to it passes no grey. */
@ColorInt internal fun clearOf(@ColorInt color: Int): Int = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
