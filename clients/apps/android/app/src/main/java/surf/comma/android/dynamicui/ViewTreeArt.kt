package surf.comma.android.dynamicui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.dynamicanimation.animation.FloatPropertyCompat
import org.json.JSONArray
import org.json.JSONObject
import surf.comma.android.R
import surf.comma.android.settings.dp
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceSpec
import kotlin.math.max
import kotlin.math.min

/** The inks a widget's drawings use: the text's own colour, the accent, and the three states. */
internal class ViewTreeInk(context: Context) {
    val text = context.getColor(R.color.token_text_primary)
    val quiet = context.getColor(R.color.token_text_tertiary)
    val brand = context.getColor(R.color.token_bg_brand_solid)
    private val success = context.getColor(R.color.token_fg_success)
    private val warning = context.getColor(R.color.token_text_warning_primary)
    private val error = context.getColor(R.color.token_text_error_primary)
    val rule = faint(0.10f)
    val track = context.getColor(R.color.token_bg_quaternary)

    fun faint(share: Float) = ColorUtils.setAlphaComponent(text, (share * 255).toInt())

    fun of(tone: String?): Int = when (tone) {
        "brand" -> brand
        "success" -> success
        "warning" -> warning
        "error" -> error
        "muted" -> faint(0.4f)
        else -> faint(0.84f)
    }

    fun series(index: Int, tone: String?): Int = if (tone != null && tone != "neutral") of(tone) else when (index) {
        0 -> text
        1 -> brand
        2 -> faint(0.4f)
        else -> faint(0.2f)
    }
}

private fun Context.captionPaint(ink: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = DesignFonts.inter(this@captionPaint, DesignFonts.regular)
    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, DesignTypography.size(Level.MICRO).sp, resources.displayMetrics)
    fontFeatureSettings = "tnum"
    color = ink
}

/** A progress bar that runs to its new value instead of jumping. */
@SuppressLint("ViewConstructor")
internal class ViewTreeProgress(context: Context, tone: String?) : View(context) {
    private val ink = ViewTreeInk(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = ink.of(tone)
    private var shown = -1f
    private val run = DesignSpring(this, SHOWN, SurfaceSpec.openAcross, 0.001f)

    fun show(share: Float) {
        // A row that comes on screen starts at its value; only a change moves.
        if (shown < 0f || !isAttachedToWindow) { run.cancel(); shown = share; invalidate() } else run.animateTo(share)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec)
            else min(MeasureSpec.getSize(widthMeasureSpec), context.dp(160)), context.dp(6))

    override fun onDraw(canvas: Canvas) {
        val round = height / 2f
        paint.color = ink.track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), round, round, paint)
        val end = width * shown.coerceIn(0f, 1f)
        if (end <= 0f) return
        paint.color = fill
        val from = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - end else 0f
        canvas.drawRoundRect(from, 0f, from + max(end, height.toFloat()), height.toFloat(), round, round, paint)
    }

    private companion object {
        val SHOWN = object : FloatPropertyCompat<ViewTreeProgress>("widgetProgress") {
            override fun getValue(view: ViewTreeProgress) = view.shown
            override fun setValue(view: ViewTreeProgress, value: Float) { view.shown = value; view.invalidate() }
        }
    }
}

/** Bars or smooth lines over a few round grid values. The words of the chart are its description. */
@SuppressLint("ViewConstructor")
internal class ViewTreeChart(context: Context, node: JSONObject) : View(context) {
    private class Series(val name: String?, val tone: String?, val values: List<Double>)

    private val ink = ViewTreeInk(context)
    private val lines = node.opt("chart") == "line"
    private val labels = node.optJSONArray("labels").strings()
    private val series = (node.optJSONArray("series").nodes().map { Series(it.words("name"), it.words("tone"), it.optJSONArray("values").numbers()) }
        .ifEmpty { listOf(Series(null, null, node.optJSONArray("values").numbers())) }).filter { it.values.isNotEmpty() }
    private val domain = ViewTree.domain(series.flatMap { it.values })
    private val ticks = ViewTree.ticks(domain.first, domain.second)
    private val caption = context.captionPaint(ink.quiet)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val text = caption.fontMetrics.let { it.descent - it.ascent }

    init {
        val unit = node.words("unit").orEmpty()
        contentDescription = listOfNotNull(node.words("title")).plus(series.map { line ->
            listOfNotNull(line.name).plus(line.values.mapIndexed { i, value -> "${labels.getOrElse(i) { "" }} ${ViewTree.format(value)}$unit" })
                .joinToString(", ")
        }).joinToString(". ")
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(HEIGHT_DP) + text.toInt())

    override fun onDraw(canvas: Canvas) {
        if (series.isEmpty()) return
        val foot = height - text - context.dp(6)
        val head = text / 2
        val side = ticks.maxOfOrNull { caption.measureText(ViewTree.format(it)) }?.plus(context.dp(8)) ?: 0f
        val room = width - side
        val span = (domain.second - domain.first).toFloat()
        fun y(value: Double) = foot - (value - domain.first).toFloat() / span * (foot - head)
        paint.style = Paint.Style.FILL
        caption.color = ink.quiet
        for (tick in ticks) {
            val at = y(tick)
            paint.color = ink.rule
            canvas.drawRect(0f, at - 0.5f, room, at + 0.5f, paint)
            canvas.drawText(ViewTree.format(tick), room + context.dp(8), at - (caption.ascent() + caption.descent()) / 2, caption)
        }
        val count = max(labels.size, series.maxOf { it.values.size })
        val slot = room / count
        if (lines) drawLines(canvas, slot, ::y) else drawBars(canvas, slot, foot, ::y)
        // As many labels as fit without touching.
        val widest = labels.maxOfOrNull(caption::measureText)?.coerceAtMost(room / 3) ?: 0f
        val every = max(1, kotlin.math.ceil((widest + context.dp(8)) / slot).toInt())
        labels.forEachIndexed { i, label ->
            if (i % every != 0) return@forEachIndexed
            val shown = TextUtils.ellipsize(label, caption, max(slot * every, widest), TextUtils.TruncateAt.END).toString()
            val x = (slot * (i + 0.5f) - caption.measureText(shown) / 2).coerceIn(0f, max(0f, room - caption.measureText(shown)))
            canvas.drawText(shown, x, height - caption.descent(), caption)
        }
    }

    private fun drawBars(canvas: Canvas, slot: Float, foot: Float, y: (Double) -> Float) {
        val wide = min(slot * 0.62f, context.dp(BAR_DP).toFloat() * series.size)
        val each = wide / series.size
        val peak = series.singleOrNull()?.values?.max()
        series.forEachIndexed { s, line ->
            line.values.forEachIndexed { i, value ->
                val left = slot * (i + 0.5f) - wide / 2 + each * s
                val top = min(y(value), foot - context.dp(2))
                paint.color = if (peak == null || (line.tone != null && line.tone != "neutral")) ink.series(s, line.tone) else if (value == peak) ink.text else ink.faint(0.22f)
                val bar = each - if (series.size > 1) context.dp(1) else 0
                canvas.drawRoundRect(left, top, left + bar, foot, bar / 2, bar / 2, paint)
            }
        }
    }

    private fun drawLines(canvas: Canvas, slot: Float, y: (Double) -> Float) {
        // The first line stands in front.
        series.withIndex().reversed().forEach { (s, line) ->
            val points = line.values.mapIndexed { i, value -> slot * (i + 0.5f) to y(value) }
            val slopes = ViewTree.slopes(points)
            path.rewind()
            points.forEachIndexed { i, (x, at) ->
                if (i == 0) path.moveTo(x, at) else {
                    val (lastX, lastY) = points[i - 1]
                    val third = (x - lastX) / 3
                    path.cubicTo(lastX + third, lastY + slopes[i - 1] * third, x - third, at - slopes[i] * third, x, at)
                }
            }
            paint.color = ink.series(s, line.tone)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = context.dp(2).toFloat()
            paint.strokeCap = Paint.Cap.ROUND
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            points.lastOrNull()?.let { (x, at) -> canvas.drawCircle(x, at, context.dp(3.5f).toFloat(), paint) }
        }
    }

    /** Which colour is which series; none for a single one. */
    val legend: List<Pair<String, Int>> = if (series.size < 2) emptyList() else series.mapIndexedNotNull { i, it -> it.name?.let { name -> name to ink.series(i, it.tone) } }

    private companion object {
        const val HEIGHT_DP = 132
        const val BAR_DP = 22
    }
}

/** One row per range on a shared scale. */
@SuppressLint("ViewConstructor")
internal class ViewTreeRanges(context: Context, node: JSONObject) : View(context) {
    private val ink = ViewTreeInk(context)
    private val least = node.finite("min") ?: 0.0
    private val most = (node.finite("max") ?: 1.0).let { if (it > least) it else least + 1 }
    private val ranges = node.optJSONArray("ranges").nodes()
    private val ticks = node.optJSONArray("ticks").strings()
    private val caption = context.captionPaint(ink.quiet)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = caption.fontMetrics.let { it.descent - it.ascent }
    private val named = ranges.any { it.words("label") != null }
    private val row get() = (if (named) text + context.dp(4) else 0f) + context.dp(BAR_DP) + context.dp(10)

    init {
        contentDescription = listOfNotNull(node.words("label")).plus(ranges.map {
            listOfNotNull(it.words("label"), "${ViewTree.format(it.finite("start") ?: least)}–${ViewTree.format(it.finite("end") ?: most)}").joinToString(" ")
        }).joinToString(". ")
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
        (row * ranges.size + if (ticks.isEmpty()) 0f else text).toInt())

    override fun onDraw(canvas: Canvas) {
        fun x(value: Double) = ((value - least) / (most - least)).coerceIn(0.0, 1.0).toFloat() * width
        ranges.forEachIndexed { i, range ->
            var top = row * i
            range.words("label")?.let { canvas.drawText(TextUtils.ellipsize(it, caption, width.toFloat(), TextUtils.TruncateAt.END).toString(), 0f, top - caption.ascent(), caption) }
            if (named) top += text + context.dp(4)
            val high = context.dp(BAR_DP).toFloat()
            paint.color = ink.track
            canvas.drawRoundRect(0f, top, width.toFloat(), top + high, high / 2, high / 2, paint)
            paint.color = ink.of(range.words("tone"))
            val from = x(range.finite("start") ?: least)
            canvas.drawRoundRect(from, top, max(x(range.finite("end") ?: most), from + high), top + high, high / 2, high / 2, paint)
        }
        ticks.forEachIndexed { i, tick ->
            val wide = caption.measureText(tick)
            val at = if (ticks.size == 1) 0f else width * i / (ticks.size - 1f)
            canvas.drawText(tick, (at - wide / 2).coerceIn(0f, max(0f, width - wide)), height - caption.descent(), caption)
        }
    }

    private companion object { const val BAR_DP = 8 }
}

/** A small diagram: geometry and tones only, as the contract allows. Its label is what is read out. */
@SuppressLint("ViewConstructor")
internal class ViewTreeDrawing(context: Context, node: JSONObject) : View(context) {
    private val ink = ViewTreeInk(context)
    private val box = BOX.matchEntire(node.optString("viewBox"))?.groupValues?.drop(1)?.map(String::toFloat)
        ?.takeIf { it[2] > 0 && it[3] > 0 && it[2] <= MOST && it[3] <= MOST }
    private val shapes = node.optJSONArray("shapes").nodes().take(MAX_SHAPES)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = context.captionPaint(ink.text)
    private val place = Matrix()
    private val path = Path()
    private val bounds = RectF()

    init {
        contentDescription = node.words("ariaLabel")
        if (contentDescription == null) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        if (box == null) visibility = GONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val ratio = box?.let { it[3] / it[2] } ?: 0f
        setMeasuredDimension(width, min(width * ratio, context.dp(MAX_HEIGHT_DP).toFloat()).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val box = box ?: return
        val scale = min(width / box[2], height / box[3])
        val left = (width - box[2] * scale) / 2 - box[0] * scale
        val top = (height - box[3] * scale) / 2 - box[1] * scale
        place.setScale(scale, scale)
        place.postTranslate(left, top)
        for (shape in shapes) {
            val fill = shape.optBoolean("fill")
            val color = ink.of(shape.words("tone"))
            val faded = ColorUtils.setAlphaComponent(color, ((color ushr 24) * (shape.finite("opacity") ?: 1.0).coerceIn(0.0, 1.0)).toInt())
            fun at(name: String) = shape.finite(name)?.toFloat()
            path.rewind()
            when (shape.opt("type")) {
                "path" -> shape.words("d")?.takeIf(PATH::matches)?.let { d -> runCatching { PathParser.createPathFromPathData(d) }.getOrNull() }?.let(path::set)
                "circle" -> path.addCircle(at("cx") ?: continue, at("cy") ?: continue, (at("r") ?: continue).coerceAtLeast(0f), Path.Direction.CW)
                "line" -> {
                    path.moveTo(at("x1") ?: continue, at("y1") ?: continue)
                    path.lineTo(at("x2") ?: continue, at("y2") ?: continue)
                }
                "rect" -> {
                    val x = at("x") ?: continue
                    val y = at("y") ?: continue
                    bounds.set(x, y, x + (at("width") ?: continue), y + (at("height") ?: continue))
                    val round = at("rx") ?: 0f
                    path.addRoundRect(bounds, round, round, Path.Direction.CW)
                }
                "polyline", "polygon" -> {
                    val points = shape.words("points")?.takeIf(POINTS::matches)?.trim()?.split(SPLIT)?.mapNotNull(String::toFloatOrNull).orEmpty()
                    points.chunked(2).filter { it.size == 2 }.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                    if (shape.opt("type") == "polygon") path.close()
                }
                "text" -> {
                    val point = floatArrayOf(at("x") ?: continue, at("y") ?: continue).also(place::mapPoints)
                    words.color = faded
                    words.textSize = (at("size") ?: 10f) * scale
                    words.textAlign = when (shape.opt("anchor")) { "middle" -> Paint.Align.CENTER; "end" -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
                    shape.words("text")?.take(MAX_TEXT)?.let { canvas.drawText(it, point[0], point[1], words) }
                    continue
                }
                else -> continue
            }
            path.transform(place)
            paint.color = faded
            paint.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            val density = resources.displayMetrics.density
            paint.strokeWidth = (at("strokeWidth") ?: 1.5f) * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.pathEffect = if (shape.optBoolean("dash")) DashPathEffect(floatArrayOf(4 * density, 3 * density), 0f) else null
            canvas.drawPath(path, paint)
        }
    }

    private companion object {
        const val MOST = 4096f
        const val MAX_SHAPES = 64
        const val MAX_TEXT = 200
        const val MAX_HEIGHT_DP = 288
        const val FIGURE = "(-?\\d+(?:\\.\\d+)?)"
        val BOX = Regex("\\s*$FIGURE\\s+$FIGURE\\s+$FIGURE\\s+$FIGURE\\s*")
        val PATH = Regex("[MmLlHhVvCcSsQqTtAaZz0-9eE+\\-.,\\s]{1,2000}")
        val POINTS = Regex("[0-9eE+\\-.,\\s]{1,2000}")
        val SPLIT = Regex("[\\s,]+")
    }
}

internal fun JSONArray?.strings(): List<String> = this?.let { array -> (0 until array.length()).map { array.opt(it)?.toString().orEmpty() } }.orEmpty()
private fun JSONArray?.numbers(): List<Double> = this?.let { array -> (0 until array.length()).map { (array.opt(it) as? Number)?.toDouble()?.takeIf(Double::isFinite) ?: 0.0 } }.orEmpty()
