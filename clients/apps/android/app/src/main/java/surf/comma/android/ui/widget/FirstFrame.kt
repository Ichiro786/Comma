package surf.comma.android.ui.widget

import android.view.View

/**
 * Runs [begin] once, on the main thread, when the frame that first draws what was just added is on its way to the
 * screen, or after [within] ms if the window is not drawing. Springs run on the clock: started before that frame, the
 * slowest of a motion, they would jump as far as it took.
 */
internal fun View.afterFirstFrame(within: Long, begin: () -> Unit) {
    val observer = viewTreeObserver
    var begun = false
    lateinit var once: Runnable
    once = Runnable {
        if (!begun) {
            begun = true
            // Whichever came first; the other would keep the view until it came.
            removeCallbacks(once)
            if (observer.isAlive) observer.unregisterFrameCommitCallback(once)
            begin()
        }
    }
    observer.registerFrameCommitCallback(once)
    postDelayed(once, within)
}
