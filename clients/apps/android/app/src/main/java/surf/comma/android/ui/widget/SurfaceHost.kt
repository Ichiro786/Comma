package surf.comma.android.ui.widget

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import surf.comma.android.R
import surf.comma.android.performance.FrameScene
import surf.comma.android.ui.AppearanceStore

/**
 * Where a dialog's [root] is put. Glass has to see the page, and a window of its own cannot, so with the glass on the
 * dialog lies in the page's window, over everything in it. A dialog built around a text field keeps its own window
 * either way: the keyboard then belongs to it, and the page behind does not move. Both close with back, which the
 * card follows, and both keep the screen reader inside while they are up.
 */
internal class SurfaceHost(
    private val activity: Activity,
    private val root: View,
    private val back: Back,
    private val keyboard: Boolean = false,
    /** In the page's window even without the glass, for a surface that has to sit beside something on the page. */
    always: Boolean = false,
    scene: FrameScene = FrameScene.DIALOG,
) {
    interface Back {
        fun progressed(progress: Float, edge: Int)
        fun cancelled()
        fun invoked()
    }

    /** Runs once the dialog is on screen. */
    var onShown: () -> Unit = {}
    /** Runs when the dialog goes with its activity, with no motion. */
    var onDestroyed: () -> Unit = {}

    /** Whether it lies in the page's own window, where the glass can see the page. */
    val inPage: Boolean = activity is ComponentActivity && activity.window.decorView.width > 0 &&
        (always || !keyboard && LiquidGlass.enabled && activity.window.decorView.isHardwareAccelerated)

    private val page get() = activity.window.decorView as ViewGroup
    private val dialog: Dialog? = if (inPage) null else window()
    private var hidden: List<Pair<View, Int>> = emptyList()
    private val pageBack = object : OnBackPressedCallback(true) {
        override fun handleOnBackProgressed(backEvent: BackEventCompat) = back.progressed(backEvent.progress, backEvent.swipeEdge)
        override fun handleOnBackCancelled() = back.cancelled()
        override fun handleOnBackPressed() = back.invoked()
    }
    private val windowBack = object : OnBackAnimationCallback {
        override fun onBackProgressed(backEvent: BackEvent) = back.progressed(backEvent.progress, backEvent.swipeEdge)
        override fun onBackCancelled() = back.cancelled()
        override fun onBackInvoked() = back.invoked()
    }

    val isShowing: Boolean get() = dialog?.isShowing ?: (root.parent != null)

    // Signing out can finish the activity while the exit is still playing; the dialog goes with it.
    private val owner = (activity as? LifecycleOwner)?.lifecycle
    private val end = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            if (!isShowing) return
            onDestroyed()
            remove()
        }
    }

    init {
        FrameScene.follow(root, scene)
    }

    fun show() {
        if (activity.isFinishing || isShowing) return
        // Only while it shows: the activity outlives every dialog over it, and would keep each one's views.
        owner?.addObserver(end)
        if (dialog != null) return dialog.show()
        // The page under it is not there for the screen reader, as it is not for the finger.
        hidden = (0 until page.childCount).map { page.getChildAt(it) }.map { it to it.importantForAccessibility }
        hidden.forEach { (view, _) -> view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        page.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        (activity as ComponentActivity).onBackPressedDispatcher.addCallback(pageBack)
        ViewCompat.requestApplyInsets(root)
        root.post { if (root.parent != null) onShown() }
    }

    fun remove() {
        owner?.removeObserver(end)
        dialog?.let { if (it.isShowing) it.dismiss(); return }
        pageBack.remove()
        page.removeView(root)
        hidden.forEach { (view, was) -> view.importantForAccessibility = was }
        hidden = emptyList()
    }

    private fun window() = Dialog(activity, R.style.Theme_Comma_Settings).apply {
        setContentView(root)
        window?.apply {
            @Suppress("DEPRECATION") run { statusBarColor = Color.TRANSPARENT; navigationBarColor = Color.TRANSPARENT }
            val light = !AppearanceStore.isNight(activity)
            WindowCompat.getInsetsController(this, decorView).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(0)
            setDimAmount(0f)
            setDecorFitsSystemWindows(false)
            // A dialog built around a text field opens with the keyboard up.
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
                if (keyboard) WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE else 0)
        }
        setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { back.invoked(); true } else false
        }
        setOnShowListener {
            // Over the dialog's own, which would take the window away with no motion.
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, windowBack)
            onShown()
        }
    }
}
