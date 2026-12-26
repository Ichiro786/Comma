package surf.comma.android.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Outline
import android.graphics.Point
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.getSystemService
import surf.comma.android.R
import surf.comma.android.chat.render.MessageContent
import surf.comma.android.chat.render.SelectableText
import surf.comma.android.chat.render.CopyTarget
import surf.comma.android.chat.render.MessageCopy
import surf.comma.android.chat.render.PreparedChatMessage
import surf.comma.android.chat.render.ChatMessageCell
import surf.comma.android.ui.theme.UiSansTypeface
import surf.comma.android.ui.widget.GlassMenuLayer

/** Copy actions and text selection on the existing message bubble. */
object MessageActionsPopup {
    private const val CARD_PADDING_DP = 6
    private const val CARD_ELEVATION_DP = 12
    private const val EDGE_DP = 12
    private const val FINGER_GAP_DP = 14

    /**
     * [fullBlocks] keeps Select all copying the whole message when a reference card splits its rows.
     * [onReply] answers the message; null where it cannot be answered. [reactions] puts the reactions over the actions.
     */
    fun show(
        anchor: View,
        item: PreparedChatMessage,
        fullBlocks: List<MessageContent> = item.contents,
        onReply: (() -> Unit)? = null,
        reactions: ReactionChoice? = null,
    ) {
        val context = anchor.context
        val reply = if (onReply != null) listOf(Entry(R.string.action_reply, "", Kind.REPLY)) else emptyList()
        val entries = reply + entriesFor(item, fullBlocks) + passOnEntries(item, fullBlocks)
        if (entries.isEmpty()) return

        val density = context.resources.displayMetrics.density
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (CARD_PADDING_DP * density).toInt(), 0, (CARD_PADDING_DP * density).toInt())
        }
        var dismiss: () -> Unit = {}
        reactions?.let { choice ->
            card.addView(ReactionRow(context, choice) { dismiss() })
        }
        entries.forEach { entry ->
            card.addView(
                TextView(context).apply {
                    text = context.getString(entry.labelRes)
                    typeface = UiSansTypeface
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(context.getColor(R.color.token_text_primary))
                    setPadding(
                        (22 * density).toInt(),
                        (14 * density).toInt(),
                        (22 * density).toInt(),
                        (14 * density).toInt(),
                    )
                    isClickable = true
                    setOnClickListener {
                        dismiss()
                        when (entry.kind) {
                            Kind.COPY -> copy(context, entry.label(context), entry.text)
                            Kind.SELECT -> anchor.post {
                                if (anchor.isAttachedToWindow) (anchor as? ChatMessageCell)?.selectText(entry.blocks)
                            }
                            Kind.REPLY -> onReply?.invoke()
                            Kind.SHARE -> share(context, entry.text)
                            Kind.READ_ALOUD ->
                                if (ReadAloud.reading == entry.text) ReadAloud.stop() else ReadAloud.start(context, entry.text)
                        }
                    }
                },
            )
        }
        val radius = context.resources.getDimension(R.dimen.radius_5xl)
        val place = placeFor(anchor, card)
        val layer = glassLayer(anchor, card, place, radius)
        if (layer != null) {
            dismiss = layer.dismiss
            return
        }
        val popup = PopupWindow(
            card,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            // The same floating card as the composer's attach menu: on the white page it needs
            // its hairline and shadow to read as a card. The window draws both, so the shadow
            // is not clipped to the content.
            setBackgroundDrawable(GradientDrawable().apply {
                setColor(context.getColor(R.color.token_bg_primary))
                cornerRadius = radius
                setStroke(1, context.getColor(R.color.token_border_primary)) // DESIGN §4: one physical pixel
            })
            elevation = CARD_ELEVATION_DP * density
        }
        dismiss = popup::dismiss
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, place.x, place.y)
    }

    /** Where [card] goes in the window: under the finger that held the message, or over it when there is no room. */
    private fun placeFor(anchor: View, card: View): Point {
        val density = card.resources.displayMetrics.density
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        card.measure(spec, spec)
        val location = IntArray(2).also(anchor::getLocationInWindow)
        val press = (anchor as? ChatMessageCell)?.pressPoint ?: PointF(anchor.width / 2f, anchor.height / 2f)
        val fingerX = location[0] + press.x.toInt()
        val fingerY = location[1] + press.y.toInt()
        val root = anchor.rootView
        val edge = (EDGE_DP * density).toInt()
        val gap = (FINGER_GAP_DP * density).toInt()
        // The bars at the top and the bottom are not the menu's.
        val bars = root.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
        val top = edge + (bars?.top ?: 0)
        val bottom = root.height - edge - (bars?.bottom ?: 0)
        val below = fingerY + gap
        val y = if (below + card.measuredHeight <= bottom) below else fingerY - gap - card.measuredHeight
        return Point(
            (fingerX - card.measuredWidth / 3).coerceIn(edge, maxOf(edge, root.width - card.measuredWidth - edge)),
            y.coerceIn(top, maxOf(top, bottom - card.measuredHeight)),
        )
    }

    private class Shown(val dismiss: () -> Unit)

    /** Shows [card] on the glass at [place]; null when it cannot be there. */
    private fun glassLayer(anchor: View, card: LinearLayout, place: Point, radius: Float): Shown? {
        val (x, y) = place.x to place.y
        val bounds = RectF(x.toFloat(), y.toFloat(), (x + card.measuredWidth).toFloat(), (y + card.measuredHeight).toFloat())
        val layer = GlassMenuLayer.over(anchor, bounds) ?: return null
        card.background = layer.backdrop(bounds, radius)
        card.elevation = CARD_ELEVATION_DP * card.resources.displayMetrics.density
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
        card.clipToOutline = true
        card.isClickable = true
        layer.show(card, x, y)
        return Shown(layer::dismiss)
    }

    internal enum class Kind { COPY, SELECT, REPLY, SHARE, READ_ALOUD }

    /** [Kind.SELECT] starts selection in the current bubble instead of copying immediately. */
    internal data class Entry(
        val labelRes: Int,
        val text: String,
        val kind: Kind = Kind.COPY,
        /** The whole logical message for Select all. */
        val blocks: List<MessageContent> = emptyList(),
    ) {
        val selects: Boolean get() = kind == Kind.SELECT
        fun label(context: Context): String = context.getString(labelRes)
    }

    internal fun entriesFor(item: PreparedChatMessage, fullBlocks: List<MessageContent>): List<Entry> {
        val copies = MessageCopy.targets(item.message.text, item.contents).map { (target, text) ->
            when (target) {
                CopyTarget.CODE -> Entry(R.string.action_copy_code, text)
                CopyTarget.FULL -> Entry(R.string.action_copy_message, text)
            }
        }
        val blocks = fullBlocks.ifEmpty { item.contents }
        val select = SelectableText.build(blocks).toString().trim()
        return if (copies.isEmpty() || select.isEmpty()) copies
            else copies + Entry(R.string.action_select_text, select, Kind.SELECT, blocks)
    }

    /** What takes the message's words elsewhere, after the copy actions. */
    internal fun passOnEntries(item: PreparedChatMessage, fullBlocks: List<MessageContent>): List<Entry> {
        val words = SelectableText.build(fullBlocks.ifEmpty { item.contents }).toString().trim()
        if (words.isEmpty()) return emptyList()
        return buildList {
            add(Entry(R.string.action_share, words, Kind.SHARE))
            add(Entry(if (ReadAloud.reading == words) R.string.action_stop_reading else R.string.action_read_aloud,
                words, Kind.READ_ALOUD))
        }
    }

    private fun share(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    /** Text from a message, such as a selection. Same clipboard label as the menu's entry. */
    fun copyMessage(context: Context, text: String) {
        if (text.isBlank()) return
        copy(context, context.getString(R.string.action_copy_message), text)
    }

    /** 代码块 header 上那颗「复制」。落点跟菜单里的「复制代码」是同一个，提示也一样。 */
    fun copyCode(context: Context, code: String) {
        if (code.isBlank()) return
        copy(context, context.getString(R.string.action_copy_code), code)
    }

    private fun copy(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService<ClipboardManager>() ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        // Android 13+ 系统自己会弹复制提示，再来一个 Toast 是重复的。
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
        }
    }
}
