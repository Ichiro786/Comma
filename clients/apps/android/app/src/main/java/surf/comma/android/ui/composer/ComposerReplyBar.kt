package surf.comma.android.ui.composer

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import surf.comma.android.R
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignTypography

/** The message being answered, over the composer's field: whose it is, its first words, and a cross that lets it go. */
@SuppressLint("ViewConstructor")
internal class ComposerReplyBar(context: Context, style: ComposerStyle, onCancel: () -> Unit) : LinearLayout(context) {
    private val title = TextView(context)
    private val words = TextView(context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPaddingRelative(style.dp(16), style.dp(10), style.dp(4), 0)
        addView(View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(style.textTertiary)
                cornerRadius = style.dp(1.5f)
            }
        }, LayoutParams(style.dp(3), style.dp(34)))
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        for (view in listOf(title, words)) {
            style.applyText(view, DesignTypography.Level.SMALL, if (view === title) DesignFonts.medium else DesignFonts.regular)
            view.maxLines = 1
            view.ellipsize = TextUtils.TruncateAt.END
            column.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        title.setTextColor(style.textPrimary)
        words.setTextColor(style.textTertiary)
        addView(column, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = style.dp(10) })
        addView(ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_composer_close))
            setColorFilter(style.textTertiary)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = context.getString(R.string.composer_reply_cancel)
            isClickable = true
            isFocusable = true
            setOnClickListener { onCancel() }
        }, LayoutParams(style.dp(44), style.dp(44)))
    }

    fun bind(reply: ComposerReply?) {
        visibility = if (reply == null) View.GONE else View.VISIBLE
        if (reply == null) return
        title.text = reply.title
        // One line of it: the breaks between its own lines are only spaces here.
        words.text = reply.words.replace('\n', ' ')
    }
}

/** What the composer shows of the message being answered. */
data class ComposerReply(val title: CharSequence, val words: String)
