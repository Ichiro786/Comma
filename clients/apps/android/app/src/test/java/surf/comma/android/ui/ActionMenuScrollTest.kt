package surf.comma.android.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import surf.comma.android.R
import surf.comma.android.scroll.widget.ScrollContainer
import surf.comma.android.ui.widget.LiquidGlass
import java.util.concurrent.TimeUnit

/** A menu with more rows than the screen holds keeps to the screen and scrolls; a shorter one is as it was. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h800dp-night-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActionMenuScrollTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private lateinit var activity: ComponentActivity
    private val picked = mutableListOf<Int>()
    private lateinit var anchor: TextView

    @Before fun start() {
        // A spring handler left by an earlier test drives nothing here.
        Class.forName("androidx.dynamicanimation.animation.AnimationHandler").getDeclaredField("sAnimatorHandler")
            .apply { isAccessible = true }.let { (it.get(null) as ThreadLocal<*>).remove() }
        controller.get().setTheme(R.style.Theme_Chat)
        activity = controller.setup().get()
    }

    @After fun stop() {
        LiquidGlass.enabled = false
        controller.pause().stop().destroy()
    }

    private fun settle(frames: Int = 90) = repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }

    /** An anchor a third of the way down, as a settings row is, and a menu of [rows] under it. */
    private fun open(rows: Int, checked: Int = -1, glass: Boolean = false) {
        LiquidGlass.enabled = glass
        anchor = TextView(activity).apply { text = "Provider" }
        activity.setContentView(FrameLayout(activity).apply {
            addView(anchor, FrameLayout.LayoutParams(dp(360), dp(48), Gravity.TOP).apply { topMargin = dp(260) })
        })
        settle(5)
        val menu = ActionMenu(activity)
        repeat(rows) { index -> menu.item("Provider $index", checked = index == checked) { picked += index } }
        menu.show(anchor)
        settle()
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun all(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(all(view.getChildAt(i)))
    }

    private fun window(): View = WindowInspector.getGlobalWindowViews().last { root -> all(root).any { it.contentDescription == "Provider 0" } }

    private fun row(index: Int) = all(window()).first { it.contentDescription == "Provider $index" }

    private fun scroll() = all(window()).filterIsInstance<ScrollContainer>().singleOrNull()

    private fun bounds(view: View): Rect {
        val at = IntArray(2).also(view::getLocationOnScreen)
        return Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)
    }

    /** Whether all of [row] shows inside the menu's card. */
    private fun shows(row: View): Boolean {
        val viewport = bounds(scroll()!!)
        val at = bounds(row)
        return at.top >= viewport.top && at.bottom <= viewport.bottom
    }

    private fun touch(root: View, action: Int, x: Float, y: Float, down: Long) {
        val at = IntArray(2).also(root::getLocationOnScreen)
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x - at[0], y - at[1], 0)
        root.dispatchTouchEvent(event)
        event.recycle()
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
    }

    /** A finger going up over the menu by [distance] px. */
    private fun swipeUp(distance: Int) {
        val root = window()
        val viewport = bounds(scroll()!!)
        val x = viewport.exactCenterX()
        var y = (viewport.bottom - dp(20)).toFloat()
        val down = SystemClock.uptimeMillis()
        touch(root, MotionEvent.ACTION_DOWN, x, y, down)
        repeat(10) {
            y -= distance / 10f
            touch(root, MotionEvent.ACTION_MOVE, x, y, down)
        }
        touch(root, MotionEvent.ACTION_UP, x, y, down)
        settle(60)
    }

    private fun draw(view: View) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        bitmap.recycle()
    }

    private fun tap(view: View) {
        val root = window()
        val at = bounds(view)
        val down = SystemClock.uptimeMillis()
        touch(root, MotionEvent.ACTION_DOWN, at.exactCenterX(), at.exactCenterY(), down)
        touch(root, MotionEvent.ACTION_UP, at.exactCenterX(), at.exactCenterY(), down)
        settle()
    }

    private fun longMenuKeepsToTheScreenAndScrolls(glass: Boolean) {
        open(30, glass = glass)
        val screen = activity.resources.displayMetrics.heightPixels
        val viewport = bounds(scroll()!!)
        assertTrue("$viewport is not inside the screen of $screen", viewport.top >= dp(12) && viewport.bottom <= screen - dp(12))
        assertTrue("$viewport covers the anchor", viewport.top >= bounds(anchor).bottom)
        assertTrue(shows(row(0)))
        assertTrue("the last row is out of view before a scroll", !shows(row(29)))

        repeat(8) { swipeUp(viewport.height()) }
        // The stretch past the end is let go only as frames are drawn.
        repeat(40) {
            draw(window())
            settle(1)
        }

        assertTrue("the last row is reached", shows(row(29)))
        assertEquals("a scroll picks nothing", emptyList<Int>(), picked)
        tap(row(29))
        assertEquals(listOf(29), picked)
        assertNull("the menu has closed", WindowInspector.getGlobalWindowViews().firstOrNull { root -> all(root).any { it.contentDescription == "Provider 0" && it.isShown } })
    }

    @Test fun `a long solid menu keeps to the screen and scrolls to its last row`() = longMenuKeepsToTheScreenAndScrolls(glass = false)

    @Test fun `a long glass menu keeps to the screen and scrolls to its last row`() = longMenuKeepsToTheScreenAndScrolls(glass = true)

    @Test fun `a short menu is as tall as its rows`() {
        open(4)
        assertNull(scroll())
        val rows = row(0).parent as ViewGroup
        assertEquals((0 until 4).sumOf { row(it).height }, rows.height)
        assertEquals(rows.height, (rows.parent as View).height)
    }

    @Test fun `a deep checked row is in view when the menu opens`() {
        open(30, checked = 24)
        assertTrue(shows(row(24)))
        assertTrue(!shows(row(0)))
    }

    @Test fun `a checked row near the top leaves the menu at its start`() {
        open(30, checked = 1)
        assertEquals(0, scroll()!!.scrollOffset)
    }
}
