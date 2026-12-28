package surf.comma.android.chat.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.withTranslation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import surf.comma.android.R
import surf.comma.android.chat.model.ChatRole
import surf.comma.android.scroll.widget.RecyclerView
import surf.comma.android.scroll.widget.RevealDrag
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignSpring

/**
 * Dragging a message to the right answers it: its row follows the finger ([RevealDrag]) and an arrow grows in beside it.
 * The phone ticks as the drag passes the point where letting go answers, and again when it comes back over it. Letting
 * go springs the row home from the finger's speed.
 *
 * The page's own rightward drag (its sidebar) keeps the strip along the left edge and everything that is not a message.
 */
internal class ReplySwipe(private val timeline: ChatTimelineView) {
    private val density = timeline.resources.displayMetrics.density
    private val threshold = THRESHOLD_DP * density

    /** What answering does; null where messages cannot be answered. */
    var onReply: ((PreparedChatMessage) -> Unit)? = null

    /** The row being dragged, by its id: the list may bind it to another view meanwhile. */
    private var rowId: Long? = null
    private var candidate: PreparedChatMessage? = null
    private var armed = false
    var travelPx = 0f
        private set
    private val spring = DesignSpring(this, TRAVEL, DesignMotion.springSize, minimumVisibleChange = 0.5f)
    private val drag = RevealDrag(
        host = timeline,
        range = threshold,
        canStart = { candidate != null && timeline.scrollState == RecyclerView.SCROLL_STATE_IDLE },
        travel = { if (candidate?.message?.id == rowId) travelPx else 0f },
        moveTo = ::follow,
        onRelease = ::release,
        toRight = true,
        onCancel = { armed = false },
    )
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = timeline.context.getColor(R.color.token_bg_tertiary) }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = timeline.context.getColor(R.color.token_text_primary)
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    /** An arrow turning back to the left, around its own centre. */
    private val arrowPath = Path().apply {
        moveTo(-1.5f * density, -5.5f * density)
        lineTo(-6f * density, -1.5f * density)
        lineTo(-1.5f * density, 2.5f * density)
        moveTo(-6f * density, -1.5f * density)
        lineTo(1.5f * density, -1.5f * density)
        cubicTo(4.5f * density, -1.5f * density, 6f * density, 0.5f * density, 6f * density, 4.5f * density)
    }

    /** Whether a rightward drag from ([x], [y]) answers a message. */
    fun takes(x: Float, y: Float): Boolean = messageAt(x, y) != null

    private fun messageAt(x: Float, y: Float): PreparedChatMessage? {
        if (onReply == null || x < EDGE_DP * density) return null
        val row = timeline.findChildViewUnder(x, y) ?: return null
        // The agent's card is answered as its words are; its own controls take their drags first.
        if (row !is ChatMessageCell) return timeline.rowOf(row)?.takeIf(::card)
        val cell = row
        val item = cell.preparedItem?.takeIf(::answerable) ?: return null
        // Code and tables scrolled away from their start go back to it first.
        return item.takeIf { !scrollsBack(cell, x - cell.left - cell.translationX, y - cell.top - cell.translationY) }
    }

    private fun scrollsBack(cell: ChatMessageCell, x: Float, y: Float): Boolean {
        for (index in 0 until cell.childCount) {
            val child = cell.getChildAt(index)
            if (child.visibility == View.VISIBLE && child.canScrollHorizontally(-1) &&
                x >= child.left && x < child.right && y >= child.top && y < child.bottom) return true
        }
        return false
    }

    fun intercepts(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) candidate = messageAt(event.x, event.y)
        return drag.intercepts(event)
    }

    fun onTouch(event: MotionEvent): Boolean = drag.onTouch(event)

    private fun follow(travel: Float) {
        val item = candidate ?: return
        spring.animation.cancel()
        if (rowId != item.message.id) {
            setTravel(0f)
            rowId = item.message.id
            // The drag owns the touch: a hold under it is no long press.
            cell()?.cancelLongPress()
        }
        val passed = travel >= threshold
        if (passed != armed) {
            armed = passed
            timeline.performHapticFeedback(if (passed) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                else HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE)
        }
        setTravel(travel)
    }

    private fun release(velocity: Float) {
        val item = candidate
        val answers = armed
        armed = false
        spring.animateTo(0f, initialVelocity = velocity)
        if (answers && item != null) onReply?.invoke(item)
    }

    private fun cell(): View? = rowId?.let { timeline.findViewHolderForItemId(it)?.itemView }

    fun offsetOf(child: View): Float =
        if (travelPx != 0f && timeline.rowOf(child)?.message?.id == rowId) travelPx else 0f

    private fun setTravel(value: Float) {
        travelPx = value
        cell()?.let(timeline::placeSideways)
        timeline.invalidate()
    }

    fun draw(canvas: Canvas) {
        if (travelPx <= 0f) return
        val cell = cell() ?: return
        val item = timeline.rowOf(cell) ?: return
        val progress = (travelPx / threshold).coerceIn(0f, 1f)
        // It grows from half its size and is seen only above it (the shared enter rule).
        val scale = (0.5f + 0.5f * progress) * if (armed) ARMED_SCALE else 1f
        val alpha = (progress * 255).toInt()
        val centerX = travelPx.coerceAtMost(threshold) - threshold / 2f
        val centerY = cell.top + cell.translationY +
            if (cell !is ChatMessageCell) cell.height / 2f else if (item.drawBubble) item.bubbleTopPx + item.bubbleHeightPx / 2f else item.cellHeightPx / 2f
        canvas.withTranslation(maxOf(centerX, RADIUS_DP * density + 4 * density), centerY) {
            scale(scale, scale)
            circle.alpha = alpha
            arrow.alpha = alpha
            drawCircle(0f, 0f, RADIUS_DP * density, circle)
            drawPath(arrowPath, arrow)
        }
    }

    companion object {
        private const val THRESHOLD_DP = 64f
        private const val RADIUS_DP = 16f
        private const val ARMED_SCALE = 1.12f
        /** The page's own drag starts here; wider than the system's back gesture. */
        private const val EDGE_DP = 40f

        private val TRAVEL = object : FloatPropertyCompat<ReplySwipe>("replyTravel") {
            override fun getValue(swipe: ReplySwipe) = swipe.travelPx
            override fun setValue(swipe: ReplySwipe, value: Float) = swipe.setTravel(value)
        }

        /** A sent message with words, a person's or an agent's: what can be answered or reacted to. */
        fun answerable(item: PreparedChatMessage): Boolean = item.message.role != ChatRole.SYSTEM &&
            item.message.cardKind == null && item.message.text.isNotBlank() &&
            item.message.status == surf.comma.android.chat.model.MessageStatus.COMPLETED

        /** A card the agent drew: its summary is what an answer quotes. */
        fun card(item: PreparedChatMessage): Boolean =
            item.message.cardKind == surf.comma.android.chat.live.LiveRowKinds.INTERACTIVE_SUMMARY && item.message.text.isNotBlank()
    }
}
