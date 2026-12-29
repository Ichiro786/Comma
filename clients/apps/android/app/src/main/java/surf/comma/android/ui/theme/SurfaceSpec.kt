package surf.comma.android.ui.theme

import android.animation.ValueAnimator
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/**
 * The one behaviour of everything that floats over a page: menus, dialogs, sheets, toasts, the emoji panel, the media
 * picker and the agent's cards. A surface takes its corners, light, springs, stretch and ticks from here and defines
 * none of its own. docs/DESIGN.md §9.1.
 */
object SurfaceSpec {
    // Shape.
    const val MENU_RADIUS_DP = 22f
    const val DIALOG_RADIUS_DP = 28f
    const val SHEET_RADIUS_DP = 28f
    const val CARD_RADIUS_DP = 20f

    // Light: a sharp line where the top edge catches it, a soft one along the bottom.
    const val EDGE_LINE_DP = 1f
    /** How far down its sides the top edge's light runs before it has faded, as a share of the height. */
    const val EDGE_FADE_SHARE = 0.22f
    /** The most of a tall sheet's height that share may take. */
    const val EDGE_FADE_MAX_DP = 72f
    /** The light under a finger on the glass. */
    const val TOUCH_GLOW_RADIUS_DP = 120f

    // Springs. A surface runs ahead along the way it comes and follows across it, so it stretches and then settles.
    /** Along the way it grows. */
    val openAlong = DesignMotion.SpringToken.response(0.36f, 0.72f)
    /** Across it. */
    val openAcross = DesignMotion.SpringToken.response(0.32f, 0.86f)
    /** Going: no bounce, and quicker than it came. */
    val close = DesignMotion.SpringToken.response(0.26f, 1f)
    /** Let go short of its limit, it goes back to rest. */
    val settle = DesignMotion.SpringToken.response(0.40f, 0.76f)

    /** The size a surface with no control to grow out of comes in from. */
    const val ENTER_SCALE = 0.86f
    /** The size a menu grows from at its anchor. */
    const val MENU_ENTER_SCALE = 0.55f

    // Stretch. Enough to read as elastic, little enough that text on it stays level.
    /** The most a surface lengthens, as a share. */
    const val MAX_STRETCH = 0.05f
    /** How much of that it narrows across. */
    const val SQUEEZE_SHARE = 0.4f
    /** The drag past a limit that spends about two thirds of the stretch. */
    const val STRETCH_REACH_DP = 160f
    /** How far a surface follows a finger that pulls it past its limit. */
    const val PULL_REACH_DP = 36f

    // Back: the preview Android's own gesture gives a window. It shrinks by a tenth and keeps to the screen.
    const val BACK_SCALE = 0.9f
    const val BACK_MARGIN_DP = 8f
    const val BACK_RADIUS_DP = 32f
    /** Quick at first, so the gesture is seen at once. */
    private val backCurve by lazy { PathInterpolator(0f, 0f, 0f, 1f) }

    // Letting go.
    const val DISMISS_SHARE = 0.3f
    const val DISMISS_DP_PER_SECOND = 900f

    /** How far along its preview a back gesture at [progress] is. */
    fun backProgress(progress: Float): Float =
        if (ValueAnimator.areAnimatorsEnabled()) backCurve.getInterpolation(progress.coerceIn(0f, 1f)) else 0f

    /** The share a surface lengthens when pulled [distance] past its limit; 0 with animations off. */
    fun stretch(distance: Float, density: Float): Float =
        if (!ValueAnimator.areAnimatorsEnabled()) 0f
        else MAX_STRETCH * (1f - exp(-abs(distance) / (STRETCH_REACH_DP * density)))

    /** How far a surface moves when pulled [distance] past its limit: with the finger at first, then hardly. */
    fun pull(distance: Float, density: Float): Float {
        val reach = PULL_REACH_DP * density
        return sign(distance) * reach * (1f - exp(-abs(distance) / (reach * 2f)))
    }
}

/**
 * Where a surface answers the hand. Each is felt once, when it happens: a drag ticks as it passes a limit, never on
 * the way there.
 */
enum class SurfaceTick(private val constant: Int) {
    /** A long press opened something. */
    HOLD(HapticFeedbackConstants.LONG_PRESS),
    /** The finger or a choice moved to another item. */
    SELECT(HapticFeedbackConstants.CLOCK_TICK),
    /** Letting go now would act. */
    ARM(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE),
    /** Letting go now would no longer act. */
    DISARM(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE),
    /** An answer was given. */
    CONFIRM(HapticFeedbackConstants.CONFIRM),
    REJECT(HapticFeedbackConstants.REJECT);

    fun on(view: View) { view.performHapticFeedback(constant) }
}
