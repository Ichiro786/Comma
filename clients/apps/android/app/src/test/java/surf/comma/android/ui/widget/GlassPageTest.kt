package surf.comma.android.ui.widget

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.R
import kotlin.math.abs

/** A panel's glass over a window whose page goes on changing under it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-night-420dpi")
class GlassPageTest {
    @After fun restore() { LiquidGlass.enabled = false }

    @Test fun `what plays under an open panel does not draw it again, and the next opening shows the page as it is then`() {
        LiquidGlass.enabled = true
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            val page = FrameLayout(activity).apply { setBackgroundColor(Color.RED) }
            activity.setContentView(page)
            ShadowLooper.idleMainLooper()
            val anchor = View(activity).also { page.addView(it, FrameLayout.LayoutParams(40, 40)) }
            ShadowLooper.idleMainLooper()
            val place = RectF(100f, 400f, 800f, 1200f)

            var layer = open(anchor, place)
            val red = middle(activity, place)
            assertTrue("the red page shows through", Color.red(red) > Color.blue(red) + 20)
            page.setBackgroundColor(Color.BLUE)
            ShadowLooper.idleMainLooper()
            val still = middle(activity, place)
            assertTrue("the panel keeps the page it opened over", abs(Color.red(still) - Color.red(red)) <= 2 && abs(Color.blue(still) - Color.blue(red)) <= 2)

            layer.dismissNow()
            layer = open(anchor, place)
            val blue = middle(activity, place)
            assertTrue("a new opening has the blue one, without the panel that was there", Color.blue(blue) > Color.red(blue) + 20)
            layer.dismissNow()
        }
    }

    private fun open(anchor: View, place: RectF): GlassMenuLayer {
        val layer = GlassMenuLayer.over(anchor, place)!!
        val card = View(anchor.context).apply {
            background = layer.backdrop(place, 40f)
            layoutParams = FrameLayout.LayoutParams(place.width().toInt(), place.height().toInt())
        }
        layer.show(FrameLayout(anchor.context).apply { addView(card) }, place.left.toInt(), place.top.toInt())
        ShadowLooper.idleMainLooper()
        return layer
    }

    private fun middle(activity: ComponentActivity, place: RectF): Int {
        val decor = activity.window.decorView
        val shot = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(activity.window, shot, { result = it }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, result)
        return shot.getPixel(place.centerX().toInt(), place.centerY().toInt())
    }
}
