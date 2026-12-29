package surf.comma.android.ui.theme

import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import surf.comma.android.R
import kotlin.math.cbrt
import kotlin.math.pow

/**
 * The colours one accent gives the app, by role. A role's lightness is fixed by what has to be read on it or against
 * it; the accent only gives the hue and as much of its strength as that lightness can hold. So no wallpaper and no
 * picked colour can make a word unreadable, and none touches the page's black (docs/DESIGN.md §2.1).
 */
internal object AccentPalette {
    /** White words on it read at 4.5:1, and so does it on black and on white. */
    private const val FILL = 0.178f
    private const val FILL_LEAST = 0.13f
    private const val MUDDY = 0.28

    /** What the agent's bubble keeps of the accent's strength: a breath of it. */
    private const val TINT = 0.3f

    /** The fill of the member's own bubble and the words on it. */
    class Bubble(@param:ColorInt val fill: Int, @param:ColorInt val text: Int)

    /**
     * The token colours for [night]: [accent] for controls, links and the like; [bubble] for the member's messages,
     * the accent when null; [agent] also lends the agent's messages a little of it.
     */
    fun tokens(@ColorInt accent: Int, @ColorInt bubble: Int?, agent: Boolean, night: Boolean): Map<Int, Int> {
        val fill = fill(accent)
        val own = bubble(bubble, accent, night)
        return buildMap {
            put(R.color.token_bg_brand_solid, fill)
            put(R.color.token_bg_brand_solid_hover, tone(accent, 0.11f))
            put(R.color.token_glass_tint_brand, fill)
            put(R.color.token_label_brand, tone(accent, if (night) 0.3f else 0.15f))
            put(R.color.token_markdown_text_link, tone(accent, if (night) 0.34f else 0.16f))
            put(R.color.token_inbox_badge_brand_bg, tone(accent, if (night) 0.014f else 0.7f))
            put(R.color.token_inbox_badge_brand_fg, tone(accent, if (night) 0.27f else 0.05f))
            put(R.color.token_surface_glow, ColorUtils.setAlphaComponent(tone(accent, if (night) 0.6f else 0.06f), 0x24))
            putAll(own(own))
            if (agent) put(R.color.token_markdown_bg_message, agent(accent, night))
        }
    }

    /** The bubble's own tokens, for a bubble coloured apart from the accent. */
    fun own(bubble: Bubble): Map<Int, Int> = buildMap {
        put(R.color.token_bubble_user, bubble.fill)
        put(R.color.token_bubble_user_text, bubble.text)
        put(R.color.bubble_code_user, ColorUtils.blendARGB(bubble.fill, if (bubble.text == Color.WHITE) Color.BLACK else Color.WHITE, 0.22f))
    }

    /** [accent] as a control's fill: as it is where it reads, or the nearest lightness that does. */
    fun fill(@ColorInt accent: Int): Int = within(accent, FILL_LEAST, FILL)

    /** [picked] as it is unless it would be lost against the page or its words would; without one, the accent's own fill. */
    fun bubble(@ColorInt picked: Int?, @ColorInt accent: Int, night: Boolean): Bubble {
        val fill = when {
            picked == null -> fill(accent)
            // Just too light for white words: a shade darker keeps them white, where black ones would look muddy.
            ColorUtils.calculateLuminance(picked) in FILL.toDouble()..MUDDY -> fill(picked)
            night -> within(picked, 0.035f, 1f)
            else -> within(picked, 0f, 0.7f)
        }
        return Bubble(fill, on(fill))
    }

    fun agent(@ColorInt accent: Int, night: Boolean): Int = tone(accent, if (night) 0.014f else 0.84f, TINT)

    /** White where it reads at 4.5:1, black everywhere else, where it always does. */
    fun on(@ColorInt fill: Int): Int = if (ColorUtils.calculateContrast(Color.WHITE, fill) >= 4.5) Color.WHITE else Color.BLACK

    private fun within(@ColorInt color: Int, least: Float, most: Float): Int {
        val now = ColorUtils.calculateLuminance(color).toFloat()
        // The targets leave a little for rounding to whole channels.
        return if (now in least..most + 0.003f) ColorUtils.setAlphaComponent(color, 255) else tone(color, now.coerceIn(least, most))
    }

    /**
     * [color] at relative luminance [y]: its hue kept, and [strength] of its chroma or as much as the screen can show
     * at that lightness. Worked in OKLab, where a blue made lighter stays blue.
     */
    fun tone(@ColorInt color: Int, y: Float, strength: Float = 1f): Int {
        val lab = lab(color)
        var low = 0f
        var high = strength
        var best = rgb(lightness(y, 0f, 0f), 0f, 0f)
        repeat(SEARCH) {
            val chroma = if (it == 0) high else (low + high) / 2f
            val a = lab[1] * chroma
            val b = lab[2] * chroma
            val rgb = rgb(lightness(y, a, b), a, b)
            if (rgb.all { channel -> channel in -0.0005f..1.0005f }) {
                best = rgb
                if (it == 0) return color(best)
                low = chroma
            } else high = chroma
        }
        return color(best)
    }

    /** The OKLab lightness at which ([a], [b]) has luminance [y]; luminance only rises with it. */
    private fun lightness(y: Float, a: Float, b: Float): Float {
        var low = 0f
        var high = 1f
        repeat(SEARCH) {
            val middle = (low + high) / 2f
            val rgb = rgb(middle, a, b)
            if (0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2] < y) low = middle else high = middle
        }
        return (low + high) / 2f
    }

    private fun lab(@ColorInt color: Int): FloatArray {
        val r = linear(Color.red(color))
        val g = linear(Color.green(color))
        val b = linear(Color.blue(color))
        val l = cbrt(0.41222147f * r + 0.53633254f * g + 0.051445995f * b)
        val m = cbrt(0.2119035f * r + 0.6806995f * g + 0.10739696f * b)
        val s = cbrt(0.08830246f * r + 0.28171884f * g + 0.6299787f * b)
        return floatArrayOf(0.21045426f * l + 0.7936178f * m - 0.004072047f * s, 1.9779985f * l - 2.4285922f * m + 0.4505937f * s,
            0.025904037f * l + 0.78277177f * m - 0.80867577f * s)
    }

    /** Linear light, which may lie outside what a screen shows. */
    private fun rgb(light: Float, a: Float, b: Float): FloatArray {
        val l = (light + 0.39633778f * a + 0.21580376f * b).let { it * it * it }
        val m = (light - 0.105561346f * a - 0.06385417f * b).let { it * it * it }
        val s = (light - 0.08948418f * a - 1.2914855f * b).let { it * it * it }
        return floatArrayOf(4.0767417f * l - 3.3077116f * m + 0.23096994f * s, -1.268438f * l + 2.6097574f * m - 0.34131938f * s,
            -0.0041960863f * l - 0.7034186f * m + 1.7076147f * s)
    }

    private fun color(rgb: FloatArray): Int = Color.rgb(channel(rgb[0]), channel(rgb[1]), channel(rgb[2]))

    private fun linear(channel: Int): Float = (channel / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }

    private fun channel(linear: Float): Int {
        val value = linear.coerceIn(0f, 1f)
        return Math.round((if (value <= 0.0031308f) value * 12.92f else 1.055f * value.pow(1 / 2.4f) - 0.055f) * 255f)
    }

    private const val SEARCH = 18
}
