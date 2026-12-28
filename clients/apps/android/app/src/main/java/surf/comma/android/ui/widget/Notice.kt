package surf.comma.android.ui.widget

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import surf.comma.android.R
import surf.comma.android.ui.kit.dp
import surf.comma.android.ui.kit.dpf
import surf.comma.android.ui.kit.glass
import surf.comma.android.ui.kit.label
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceSpec

/**
 * A short word about what just happened, in the app's own capsule under the status bar. It drops in, may be flicked
 * back up, and leaves by itself. A place with no window of its own (a service, an activity on its way out) has only
 * the system's toast.
 */
object Notice {
    fun show(context: Context, @StringRes text: Int) = show(context, context.getText(text))

    fun show(context: Context, text: CharSequence) {
        val activity = activityOf(context)
        val page = activity?.takeIf { !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() }?.window?.decorView as? ViewGroup
        if (page == null) return Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        // One at a time: a second word takes the first one's place.
        (page.findViewById<ViewGroup>(R.id.notice) as? Capsule)?.let(page::removeView)
        Capsule(page.context, page, text).also { page.addView(it, ViewGroup.LayoutParams(-1, -2)) }.enter()
    }

    private tailrec fun activityOf(context: Context?): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> activityOf(context.baseContext)
        else -> null
    }

    @SuppressLint("ClickableViewAccessibility", "ViewConstructor") // It says something and takes no click.
    private class Capsule(context: Context, page: ViewGroup, words: CharSequence) : FrameLayout(context) {
        private val card: TextView = context.label(Level.SMALL, R.color.token_text_primary, DesignFonts.medium, lines = 2).apply {
            text = words
            gravity = Gravity.CENTER
            minHeight = context.dp(44)
            setPadding(context.dp(18), context.dp(6), context.dp(18), context.dp(6))
            glass()
            foreground = SurfaceLight(context, context.dpf(22f))
            alpha = 0f
        }
        private val motion = SurfaceMotion(card)
        private val leave = Runnable { leave(0f) }
        private var downY = 0f
        private var downAt = 0L

        init {
            id = R.id.notice
            clipChildren = false
            clipToPadding = false
            val top = ViewCompat.getRootWindowInsets(page)?.getInsets(WindowInsetsCompat.Type.statusBars())?.top
                ?: (context.resources.displayMetrics.density * 32).toInt()
            setPadding(context.dp(16), top + context.dp(8), context.dp(16), context.dp(24))
            addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
            card.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downY = event.rawY; downAt = event.eventTime; removeCallbacks(leave) }
                    MotionEvent.ACTION_MOVE -> motion.drag(0f, (event.rawY - downY).let { if (it > 0) SurfaceSpec.pull(it, resources.displayMetrics.density) else it },
                        limit = card.height * 0.5f)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val speed = (event.rawY - downY) * 1000f / (event.eventTime - downAt).coerceAtLeast(1L)
                        if (motion.release(0f, speed, limit = card.height * 0.5f)) leave(speed) else stay()
                    }
                }
                true
            }
        }

        fun enter() {
            announceForAccessibility(card.text)
            card.post { motion.open(card.width / 2f, 0f) }
            stay()
        }

        private fun stay() {
            val listened = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
            postDelayed(leave, if (listened) LISTENED_MS else SHOWN_MS)
        }

        private fun leave(speed: Float) {
            removeCallbacks(leave)
            motion.close(speed) { (parent as? ViewGroup)?.removeView(this) }
        }
    }

    private const val SHOWN_MS = 2_400L
    private const val LISTENED_MS = 8_000L
}
