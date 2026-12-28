package surf.comma.android.ui.widget

import android.animation.ValueAnimator
import android.view.View
import android.window.BackEvent
import androidx.dynamicanimation.animation.FloatPropertyCompat
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.SurfaceSpec
import surf.comma.android.ui.theme.SurfaceTick
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * How one floating card comes, follows a hand and goes. It comes along [alongY] first and across after, so it
 * stretches out of its anchor and settles. A finger or the back gesture may take it at any point of the way, and
 * letting go carries on from where it is with the speed it has; nothing here waits for an animation to end.
 *
 * It only moves the card's own transform: the card is never laid out again, and what is under it is drawn once.
 */
internal class SurfaceMotion(
    private val card: View,
    private val from: Float = SurfaceSpec.ENTER_SCALE,
    /** Which way it grows: down or up out of an anchor, or false for sideways. */
    private val alongY: Boolean = true,
    /** How much of the card is there, from 0 to 1, for whatever dims behind it. */
    private val onPresence: (Float) -> Unit = {},
) {
    private val density = card.resources.displayMetrics.density
    // How far each axis has come: 0 at the anchor, 1 at rest. The stretch of a drag is laid over it.
    private var along = 0f
    private var across = 0f
    private var pullX = 0f
    private var pullY = 0f
    private var back = 0f
    private var backEdge = 0f
    private var armed = false
    private var leaving = false
    private var gone: (() -> Unit)? = null
    private val springAlong = DesignSpring(this, ALONG, SurfaceSpec.openAlong, STEP)
    private val springAcross = DesignSpring(this, ACROSS, SurfaceSpec.openAcross, STEP)
    private val springX = DesignSpring(this, PULL_X, SurfaceSpec.settle, 0.5f)
    private val springY = DesignSpring(this, PULL_Y, SurfaceSpec.settle, 0.5f)
    private val springBack = DesignSpring(this, BACK, SurfaceSpec.settle, STEP)

    val isLeaving: Boolean get() = leaving

    /** Grows out of ([pivotX], [pivotY]) in the card's own coordinates; its middle without them. */
    fun open(pivotX: Float? = null, pivotY: Float? = null) {
        pivotX?.let { card.pivotX = it }
        pivotY?.let { card.pivotY = it }
        leaving = false
        gone = null
        place()
        springAlong.use(SurfaceSpec.openAlong)
        springAcross.use(SurfaceSpec.openAcross)
        springAlong.animateTo(1f)
        springAcross.animateTo(1f)
    }

    /** Follows a finger that has pulled the card ([dx], [dy]) from rest, against the card's own elastic. */
    fun drag(dx: Float, dy: Float, limit: Float = card.height * SurfaceSpec.DISMISS_SHARE) {
        if (leaving) return
        springX.cancel()
        springY.cancel()
        pullX = SurfaceSpec.pull(dx, density)
        pullY = dy
        arm(abs(dy) >= limit)
        place()
    }

    /** The card's resting place moved by -[dy]: it stays where it is seen and springs to the new one. */
    fun carry(dy: Float) {
        pullY += dy
        place()
        springY.animateTo(0f)
    }

    /** Lets go at ([vx], [vy]) px/s: true when that sends the card away, which the caller then closes. */
    fun release(vx: Float, vy: Float, limit: Float = card.height * SurfaceSpec.DISMISS_SHARE): Boolean {
        val flung = abs(vy) >= SurfaceSpec.DISMISS_DP_PER_SECOND * density && vy * pullY > 0f
        if (flung || abs(pullY) >= limit) return true
        armed = false
        springX.animateTo(0f, vx * 0.2f)
        springY.animateTo(0f, vy)
        return false
    }

    private fun arm(now: Boolean) {
        if (now == armed) return
        armed = now
        (if (now) SurfaceTick.ARM else SurfaceTick.DISARM).on(card)
    }

    /** Follows the back gesture at [progress] from [edge]: the card shrinks and leans away from the finger. */
    fun backProgressed(progress: Float, edge: Int) {
        if (leaving) return
        springBack.cancel()
        backEdge = if (edge == BackEvent.EDGE_RIGHT) -1f else 1f
        back = SurfaceSpec.backProgress(progress)
        place()
    }

    fun backCancelled() = springBack.animateTo(0f)

    /**
     * Goes the way it came, from wherever it is, carrying on at [vy] px/s when a finger threw it. [done] runs once,
     * when nothing of it is left to see.
     */
    fun close(vy: Float = 0f, done: () -> Unit) {
        if (leaving) return
        leaving = true
        gone = done
        springAlong.use(SurfaceSpec.close)
        springAcross.use(SurfaceSpec.close)
        if (vy != 0f && ValueAnimator.areAnimatorsEnabled()) springY.animateTo(pullY + vy * CARRY_SECONDS, vy)
        springAcross.animateTo(0f)
        springAlong.animateTo(0f)
        finish()
    }

    /** Ends at once and leaves the card at rest. */
    fun cancel() {
        listOf(springAlong, springAcross, springX, springY, springBack).forEach { it.cancel() }
        gone = null
    }

    private fun place() {
        val length = from + (1f - from) * along
        val breadth = from + (1f - from) * across
        val stretch = SurfaceSpec.stretch(pullY, density)
        val shrink = 1f - (1f - SurfaceSpec.BACK_SCALE) * back
        val squeeze = 1f - stretch * SurfaceSpec.SQUEEZE_SHARE
        val y = if (alongY) length else breadth
        val x = if (alongY) breadth else length
        card.scaleY = y * shrink * (1f + stretch)
        card.scaleX = x * shrink * squeeze
        card.translationX = pullX + backEdge * back * max(0f, card.width / 20f - SurfaceSpec.BACK_MARGIN_DP * density)
        card.translationY = pullY
        val seen = min(along, across).coerceIn(0f, 1f)
        // All there well before it is full size, and gone well before it is back: a small card is not a ghost of one.
        card.alpha = ((seen - UNSEEN) / (SEEN - UNSEEN)).coerceIn(0f, 1f)
        val pulled = if (card.height > 0) (abs(pullY) / card.height).coerceIn(0f, 1f) else 0f
        onPresence(seen * (1f - back * BACK_DIM) * (1f - pulled))
        if (leaving) finish()
    }

    private fun finish() {
        if (!leaving || along > STEP * 2 || across > STEP * 2) return
        val done = gone ?: return
        gone = null
        springX.cancel()
        springY.cancel()
        springBack.cancel()
        done()
    }

    private companion object {
        const val STEP = 0.002f
        const val UNSEEN = 0.1f
        const val SEEN = 0.6f
        const val BACK_DIM = 0.4f
        const val CARRY_SECONDS = 0.12f

        fun property(name: String, get: (SurfaceMotion) -> Float, set: (SurfaceMotion, Float) -> Unit) =
            object : FloatPropertyCompat<SurfaceMotion>(name) {
                override fun getValue(motion: SurfaceMotion) = get(motion)
                override fun setValue(motion: SurfaceMotion, value: Float) { set(motion, value); motion.place() }
            }

        val ALONG = property("surfaceAlong", { it.along }, { m, v -> m.along = v })
        val ACROSS = property("surfaceAcross", { it.across }, { m, v -> m.across = v })
        val PULL_X = property("surfacePullX", { it.pullX }, { m, v -> m.pullX = v })
        val PULL_Y = property("surfacePullY", { it.pullY }, { m, v -> m.pullY = v })
        val BACK = property("surfaceBack", { it.back }, { m, v -> m.back = v })
    }
}
