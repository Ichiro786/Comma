package surf.comma.android.ui.widget

import android.view.View
import androidx.dynamicanimation.animation.FloatPropertyCompat
import surf.comma.android.ui.theme.DesignMotion
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.SurfaceSpec
import kotlin.math.roundToInt

/**
 * The height of a card in the chat as it changes: a card that opens, closes into its receipt or says one thing more
 * runs to its new height on the surfaces' spring, and can be sent elsewhere on its way. The [row] asks it while it
 * measures; a card that is only now put on the page stands at its height at once.
 */
internal class CardStretch(private val row: View) {
    private var target = 0
    private var shown = 0f
    private val spring = DesignSpring(this, SHOWN, SurfaceSpec.openAlong, minimumVisibleChange = 0.5f)

    val height: Int get() = shown.roundToInt()

    /** The height to stand at now, on the way to [natural]. */
    fun follow(natural: Int): Int {
        if (natural != target || shown <= 0f) {
            target = natural
            if (shown > 0f && row.isAttachedToWindow && row.isLaidOut) spring.animateTo(natural.toFloat()) else stand(natural)
        }
        return height
    }

    /** Another card, or the same one from [from] high: the next [follow] starts there. */
    fun reset(from: Int = 0) {
        spring.animation.cancel()
        target = 0
        shown = from.toFloat()
    }

    private fun stand(at: Int) {
        spring.animation.cancel()
        shown = at.toFloat()
    }

    private companion object {
        val SHOWN = object : FloatPropertyCompat<CardStretch>("cardHeight") {
            override fun getValue(card: CardStretch) = card.shown
            override fun setValue(card: CardStretch, value: Float) {
                card.shown = value.coerceAtLeast(1f)
                card.row.requestLayout()
            }
        }
    }
}

/** What a card now says comes in over what it said: the words change while the card runs to their height. */
internal fun View.comeIn() {
    if (!isAttachedToWindow) return
    animate().cancel()
    alpha = 0f
    animate().alpha(1f).setDuration(DesignMotion.durationMillis(DesignMotion.stateChange)).start()
}
