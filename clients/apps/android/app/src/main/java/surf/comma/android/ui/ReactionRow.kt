package surf.comma.android.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.FloatPropertyCompat
import surf.comma.android.R
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.selectionTick
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignSpring

/** What reacting to a message does, for its menu: [current] is the reaction it has now. */
class ReactionChoice(
    val current: String?,
    /** Reacts, or takes the reaction back with null. */
    val onReact: (String?) -> Unit,
    /** Opens every emoji, out of the control given, for the message given. */
    val onMore: (message: View, from: View) -> Unit,
)

/** The quick reactions over a message's menu, then a button to every emoji. Choosing the current one takes it back. */
@SuppressLint("ViewConstructor")
internal class ReactionRow(context: Context, choice: ReactionChoice, message: View, dismiss: () -> Unit) : LinearLayout(context) {
    private val line = Paint().apply { color = context.getColor(R.color.token_border_primary) }

    init {
        setWillNotDraw(false)
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(4), dp(8), dp(8))
        // A reaction from the full list joins the row, so it can be taken back here.
        val shown = if (choice.current == null || choice.current in QUICK) QUICK else QUICK.dropLast(1) + choice.current
        for (emoji in shown) {
            val chosen = emoji == choice.current
            addView(TextView(context).apply {
                text = emoji
                textSize = 24f
                gravity = Gravity.CENTER
                includeFontPadding = false
                contentDescription = context.getString(if (chosen) R.string.reaction_remove_named else R.string.reaction_add, emoji)
                isSelected = chosen
                if (chosen) background = circle(context)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectionTick()
                    dismiss()
                    if (!chosen) EmojiRecents.used(context, emoji)
                    choice.onReact(emoji.takeUnless { chosen })
                }
            }, LayoutParams(dp(44), dp(44)))
        }
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_plus_small)
            setColorFilter(context.getColor(R.color.token_text_secondary))
            scaleType = ImageView.ScaleType.CENTER
            background = android.graphics.drawable.InsetDrawable(circle(context), dp(6))
            contentDescription = context.getString(R.string.reaction_more)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                // The panel grows from here as the menu goes back.
                choice.onMore(message, this)
                dismiss()
            }
        }, LayoutParams(dp(44), dp(44)))
        if (ValueAnimator.areAnimatorsEnabled()) for (index in 0 until childCount) popIn(getChildAt(index), index)
    }

    /** A hairline between the reactions and the actions. */
    override fun onDraw(canvas: Canvas) = canvas.drawRect(0f, height - 1f, width.toFloat(), height.toFloat(), line)

    /** Each comes in a little after the one before it, growing from half its size. */
    private fun popIn(view: View, index: Int) {
        show(view, 0.5f)
        val spring = DesignSpring(view, POP, DesignMotion.springScale, 0.002f)
        postDelayed({ spring.animateTo(1f) }, index * STAGGER_MS)
    }

    private companion object {
        val QUICK = listOf("👍", "❤️", "😂", "🎉", "🤔", "👎")
        const val STAGGER_MS = 24L

        fun circle(context: Context) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(context.getColor(R.color.token_surface_ink))
        }

        fun show(view: View, scale: Float) {
            view.scaleX = scale
            view.scaleY = scale
            view.alpha = ((scale - 0.5f) * 2f).coerceIn(0f, 1f)
        }

        val POP = object : FloatPropertyCompat<View>("reactionPop") {
            override fun getValue(view: View) = view.scaleX
            override fun setValue(view: View, value: Float) = show(view, value)
        }
    }
}
