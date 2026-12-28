package surf.comma.android.dynamicui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import kotlin.math.max
import kotlin.math.min

/**
 * Puts a widget's children under each other, beside each other or in columns with one gap between those on show, so
 * a child that a condition hides leaves no hole. A row that runs out of width goes on below.
 */
internal class ViewTreeLayout(context: Context, private val kind: Kind, private val gap: Int, private val align: String?,
                              private val justify: String? = null, private val wraps: Boolean = true, private val columns: Int = 1,
                              private val across: Int = gap) : ViewGroup(context) {
    enum class Kind { STACK, ROW, GRID }

    private class Line(val views: MutableList<View> = ArrayList(), var width: Int = 0, var height: Int = 0)
    private val lines = ArrayList<Line>()

    private val shown get() = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        fun most(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.AT_MOST)
        lines.clear()
        when (kind) {
            Kind.STACK -> shown.forEach { child ->
                // Words are measured at the full width either way; only what has a size of its own keeps it.
                val own = child.layoutParams.width == LayoutParams.WRAP_CONTENT
                child.measure(if (own || align == "start" || align == "center" || align == "end") most(room) else exactly(room), free)
                lines += Line(mutableListOf(child), child.measuredWidth, child.measuredHeight)
            }
            Kind.ROW -> {
                var line = Line()
                val children = shown
                children.forEachIndexed { index, child ->
                    child.measure(most(room), free)
                    val used = if (line.views.isEmpty()) 0 else line.width + gap
                    if (line.views.isNotEmpty() && used + child.measuredWidth > room) {
                        if (wraps) {
                            lines += line
                            line = Line()
                        } else {
                            // The rest still need some room of their own.
                            val left = room - used - (children.size - index - 1) * (gap + room / (children.size * 2))
                            child.measure(most(max(left, room / (children.size * 2))), free)
                        }
                    }
                    line.width += (if (line.views.isEmpty()) 0 else gap) + child.measuredWidth
                    line.height = max(line.height, child.measuredHeight)
                    line.views += child
                }
                if (line.views.isNotEmpty()) lines += line
            }
            Kind.GRID -> {
                val width = ((room - across * (columns - 1)) / columns).coerceAtLeast(1)
                shown.chunked(columns).forEach { row ->
                    row.forEach { it.measure(exactly(width), free) }
                    lines += Line(row.toMutableList(), room, row.maxOf(View::getMeasuredHeight))
                }
            }
        }
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> room
            else -> min(room, lines.maxOfOrNull(Line::width) ?: 0)
        }
        setMeasuredDimension(width + paddingLeft + paddingRight,
            paddingTop + paddingBottom + lines.sumOf(Line::height) + gap * (lines.size - 1).coerceAtLeast(0))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val room = width - paddingLeft - paddingRight
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun place(child: View, x: Int, y: Int) {
            val left = paddingLeft + if (rtl) room - x - child.measuredWidth else x
            child.layout(left, y, left + child.measuredWidth, y + child.measuredHeight)
        }
        var y = paddingTop
        for (line in lines) {
            val spare = (room - line.width).coerceAtLeast(0)
            var x = when (kind) {
                Kind.STACK -> when (align) { "center" -> spare / 2; "end" -> spare; else -> 0 }
                Kind.ROW -> if (justify == "end") spare else 0
                Kind.GRID -> 0
            }
            val between = if (kind == Kind.ROW && justify == "between" && line.views.size > 1) spare / (line.views.size - 1) else 0
            for (child in line.views) {
                val down = if (kind != Kind.ROW) 0 else when (align) {
                    "start" -> 0
                    "end" -> line.height - child.measuredHeight
                    else -> (line.height - child.measuredHeight) / 2
                }
                place(child, x, y + down)
                x += child.measuredWidth + (if (kind == Kind.GRID) across else gap) + between
            }
            y += line.height + gap
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    override fun shouldDelayChildPressedState() = false
}
