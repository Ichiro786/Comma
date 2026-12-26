package surf.comma.android.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.widget.doAfterTextChanged
import androidx.customview.widget.ExploreByTouchHelper
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import surf.comma.android.R
import surf.comma.android.scroll.widget.LinearLayoutManager
import surf.comma.android.scroll.widget.RecyclerView
import surf.comma.android.tasks.list.searchField
import surf.comma.android.ui.kit.CommaSheet
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.selectionTick

/** Every emoji, to react with: a grid in the Unicode order that a search in English or Chinese narrows. */
class EmojiSheet(activity: ComponentActivity, private val onPick: (String) -> Unit) :
    CommaSheet(activity, activity.getString(R.string.emoji_title)) {
    private val list = RecyclerView(activity)
    private var catalog: EmojiCatalog? = null
    private var rows: List<List<Emoji>> = emptyList()
    internal val field: EditText
    private val chinese = activity.resources.configuration.locales[0].language == "zh"

    init {
        val search = searchField(activity, activity.getString(R.string.emoji_search))
        field = (0 until search.childCount).firstNotNullOf { search.getChildAt(it) as? EditText }
        field.doAfterTextChanged { refill() }
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = Rows()
        list.itemAnimator = null
        list.clipToPadding = false
        list.setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(16))
        setContent(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(44)).apply {
                marginStart = activity.dp(16); marginEnd = activity.dp(16)
            })
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        activity.lifecycleScope.launch {
            catalog = EmojiCatalog.load(activity)
            refill()
        }
    }

    private fun refill() {
        val all = catalog ?: return
        val query = field.text.toString()
        // Each group starts a row of its own.
        rows = if (query.isBlank()) all.groups.flatMap { it.chunked(COLUMNS) } else all.search(query).chunked(COLUMNS)
        @Suppress("NotifyDataSetChanged") list.adapter?.notifyDataSetChanged()
        list.scrollToPosition(0)
    }

    private inner class Rows : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = RowHolder(EmojiRow(parent.context, chinese) {
            list.selectionTick()
            dismiss()
            onPick(it.text)
        })
        override fun onBindViewHolder(holder: RowHolder, position: Int) { holder.row.emoji = rows[position] }
    }

    private class RowHolder(val row: EmojiRow) : RecyclerView.ViewHolder(row)

    private companion object { const val COLUMNS = 8 }
}

/** One row of the grid, drawn by itself: a view for each emoji would be eight times as many to lay out and bind. */
@android.annotation.SuppressLint("ViewConstructor")
internal class EmojiRow(context: Context, private val chinese: Boolean, private val onPick: (Emoji) -> Unit) : View(context) {
    var emoji: List<Emoji> = emptyList()
        set(value) {
            field = value
            pressed = -1
            helper.invalidateRoot()
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dp(28).toFloat()
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.token_text_primary)
    }
    private val press = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.token_bg_tertiary) }
    private var pressed = -1
    private val helper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float) = at(x).takeIf { it >= 0 } ?: HOST_ID
        override fun getVisibleVirtualViews(ids: MutableList<Int>) { ids += emoji.indices }
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val shown = emoji.getOrNull(id)
            node.contentDescription = shown?.let { if (chinese) it.chinese else it.english }.orEmpty()
            node.className = android.widget.Button::class.java.name
            node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK)
            val cell = width / COLUMNS
            @Suppress("DEPRECATION")
            node.setBoundsInParent(android.graphics.Rect(id * cell, 0, (id + 1) * cell, height))
        }
        override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            emoji.getOrNull(id)?.let(onPick)
            sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }

    init {
        androidx.core.view.ViewCompat.setAccessibilityDelegate(this, helper)
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(46))
    }

    private fun at(x: Float): Int = (x / (width / COLUMNS.toFloat())).toInt().takeIf { it in emoji.indices } ?: -1

    override fun dispatchHoverEvent(event: MotionEvent) = helper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = at(event.x); invalidate() }
            MotionEvent.ACTION_UP -> {
                val chosen = pressed.takeIf { it >= 0 && it == at(event.x) }
                pressed = -1
                invalidate()
                if (chosen != null) { performClick(); onPick(emoji[chosen]) }
            }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        val cell = width / COLUMNS.toFloat()
        val baseline = height / 2f - (paint.ascent() + paint.descent()) / 2f
        emoji.forEachIndexed { index, item ->
            val center = cell * (index + 0.5f)
            if (index == pressed) canvas.drawCircle(center, height / 2f, height / 2f, press)
            canvas.drawText(item.text, center, baseline, paint)
        }
    }

    private companion object { const val COLUMNS = 8 }
}
