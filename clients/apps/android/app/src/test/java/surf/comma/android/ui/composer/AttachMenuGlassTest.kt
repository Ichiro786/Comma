package surf.comma.android.ui.composer

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.children
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.R
import surf.comma.android.ui.widget.LiquidGlass
import java.io.File
import java.util.concurrent.TimeUnit

/** The "+" menu on the composer's glass: it opens out of "+", over the window, and a held finger slides on to a row. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-night-420dpi")
class AttachMenuGlassTest {
    @After fun restore() { LiquidGlass.enabled = false }

    private fun withMenu(block: (ComponentActivity, FrameLayout, AttachMenuView, View, MutableList<AttachEntry>) -> Unit) {
        LiquidGlass.enabled = true
        // Springs left by an earlier test in this process would tick on its frames, not on this window's.
        Class.forName("androidx.dynamicanimation.animation.AnimationHandler").getDeclaredField("sAnimatorHandler")
            .apply { isAccessible = true }.let { (it.get(null) as ThreadLocal<*>).remove() }
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            val page = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
            val style = ComposerStyle(activity)
            val plus = View(activity).apply { setBackgroundColor(Color.DKGRAY) }
            page.addView(plus, FrameLayout.LayoutParams(style.dp(48), style.dp(48)).apply { leftMargin = style.dp(12); topMargin = style.dp(760) })
            val chosen = mutableListOf<AttachEntry>()
            lateinit var menu: AttachMenuView
            menu = AttachMenuView(activity, style, onEntry = { chosen += it; menu.hide() }, onDismiss = { menu.hide() })
            menu.bind(AttachMenuState(8, 8))
            page.addView(menu, FrameLayout.LayoutParams(-1, -1))
            activity.setContentView(page)
            settle(activity)
            block(activity, page, menu, plus, chosen)
        }
    }

    @Test fun `it covers plus while open and gives it back when it closes`() = withMenu { activity, page, menu, plus, _ ->
        menu.show(plus)
        // The card opens once its first frame is on screen.
        shoot(activity, "plus-menu-dark-glass")
        settle(activity)
        assertSame("over the whole window", activity.window.decorView, menu.parent)
        val card = IntArray(2).also(menu.card::getLocationInWindow)
        val at = IntArray(2).also(plus::getLocationInWindow)
        assertEquals(at[0], card[0])
        assertEquals(at[1] + plus.height, card[1] + menu.card.height)
        val open = shoot(activity, "plus-menu-dark-glass")
        val glass = open.getPixel(card[0] + menu.card.width / 2, card[1] + (menu.card.height * 0.04f).toInt())
        assertTrue("the card's top is glass, not the black page", Color.red(glass) > 12)
        menu.hide()
        settle(activity)
        assertSame("back in its page", page, menu.parent)
        assertFalse(menu.shown)
        assertEquals(View.GONE, menu.visibility)
        assertEquals(1f, plus.alpha, 0f)
        menu.show(plus)
        settle(activity)
        assertTrue(menu.shown && menu.card.isShown)
    }

    @Test fun `a sliding finger chooses the row it lets go on, and none outside them`() = withMenu { activity, _, menu, plus, chosen ->
        menu.show(plus)
        settle(activity)
        fun centre(entry: Int): Pair<Float, Float> {
            val row = descendants(menu).single { it.contentDescription == activity.getString(entry) }
            val at = IntArray(2).also(row::getLocationOnScreen)
            return at[0] + row.width / 2f to at[1] + row.height / 2f
        }
        val (x, y) = centre(R.string.composer_attach_files)
        menu.slide(x, y)
        menu.slide(x, 20f)
        assertFalse("nothing is under the finger", menu.release())
        assertTrue(menu.shown)
        val (px, py) = centre(R.string.composer_attach_photos)
        // The same slide by a finger that came down on the card itself.
        val down = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to y, MotionEvent.ACTION_MOVE to y - 60f, MotionEvent.ACTION_MOVE to py, MotionEvent.ACTION_UP to py)) {
            val event = MotionEvent.obtain(down, down + 16, action, px, at, 0)
            menu.dispatchTouchEvent(event)
            event.recycle()
        }
        assertEquals(listOf(AttachEntry.PHOTOS), chosen)
        assertFalse(menu.shown)
    }

    private fun shoot(activity: ComponentActivity, name: String): Bitmap {
        val decor = activity.window.decorView
        val shot = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(activity.window, shot, { result = it }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, result)
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return shot
    }

    /** Frames of a window: this one is only drawn when asked, so its draw pass is asked for. */
    private fun settle(activity: ComponentActivity) = repeat(60) {
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        activity.window.decorView.viewTreeObserver.dispatchOnPreDraw()
    }
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) view.children.forEach { yieldAll(descendants(it)) }
    }
}
