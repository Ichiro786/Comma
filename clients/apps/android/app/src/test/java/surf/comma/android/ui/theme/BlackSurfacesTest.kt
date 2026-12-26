package surf.comma.android.ui.theme

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.R
import surf.comma.android.chat.demo.ChatBubblesDemoActivity
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.settings.desktop.DesktopHarness
import surf.comma.android.settings.desktop.MemoryPage
import surf.comma.android.settings.desktop.ModelsPage
import surf.comma.android.settings.desktop.desktopContext
import surf.comma.android.settings.desktop.json
import surf.comma.android.tasks.demo.TasksDemoActivity
import surf.comma.android.ui.composer.demo.ComposerDemoActivity
import surf.comma.android.ui.kit.CommaSheet
import surf.comma.android.ui.widget.LiquidGlass
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Whole screens drawn by the hardware renderer: in the dark the ground of every one is #000000, so an OLED turns
 * those pixels off. Each picture is kept in `build/surfaces` to look at.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BlackSurfacesTest {
    private val h = DesktopHarness()

    @After fun restore() {
        LiquidGlass.enabled = false
        h.owner.cancel()
    }

    @Config(sdk = [35], qualifiers = DARK)
    @Test fun `every dark screen stands on black`() = screens("dark") { name, shot ->
        val counts = HashMap<Int, Int>()
        for (y in 0 until shot.height step 3) for (x in 0 until shot.width step 3) counts.merge(shot.getPixel(x, y), 1, Int::plus)
        val ground = counts.maxBy { it.value }
        assertEquals("$name stands on #%06X".format(ground.key and 0xFFFFFF), Color.BLACK, ground.key)
        val share = ground.value * 100 / counts.values.sum()
        assertTrue("only $share% of $name is black", share >= 40)
    }

    @Config(sdk = [35], qualifiers = LIGHT)
    @Test fun `light screens stay light`() = screens("light") { name, shot ->
        assertTrue("$name is light", Color.luminance(shot.getPixel(shot.width / 2, 4)) > 0.1f)
    }

    private fun screens(theme: String, check: (String, Bitmap) -> Unit) {
        for (glass in listOf(false, true)) {
            LiquidGlass.enabled = glass
            val kind = "$theme-${if (glass) "glass" else "solid"}"
            fun shot(name: String, window: Window) {
                val picture = shoot(window)
                File("build/surfaces").apply { mkdirs() }.resolve("$name-$kind.png").outputStream().use {
                    picture.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                check("$name-$kind", picture)
            }
            for ((name, type) in listOf("tasks" to TasksDemoActivity::class.java, "bubbles" to ChatBubblesDemoActivity::class.java,
                "composer" to ComposerDemoActivity::class.java)) {
                Robolectric.buildActivity(type, Intent().putExtra("night", theme == "dark")).use { controller ->
                    controller.setup()
                    settle()
                    shot(name, controller.get().window)
                }
            }
            page { activity, frame ->
                val ctx = desktopContext(activity, h)
                h.core.on("standingMemory.read") { json("enabled" to true, "statements" to org.json.JSONArray(listOf(
                    json("id" to "s1", "text" to "Prefers short answers", "origin" to "auto", "createdAt" to "2026-01-02T03:04:05Z")))) }
                for ((name, page) in listOf("memory" to MemoryPage(ctx), "models" to ModelsPage(ctx))) {
                    frame.removeAllViews()
                    frame.addView(page.view, FrameLayout.LayoutParams(-1, -1))
                    settle()
                    shot(name, activity.window)
                }
                ConfirmDialog(activity, "Forget this memory?", "Prefers short answers", "Forget", destructive = true) {}.show()
                settle()
                // The dialog's own window is translucent; its card is what must be black.
                val dialog = ShadowDialog.getLatestDialog()
                val card = dialog.window!!.decorView.findViewById<View>(R.id.settings_dialog_confirm)
                assertTrue(card.isShown)
                shotOf("dialog-$kind", dialog.window!!)
                dialog.dismiss()
            }
            page { activity, _ ->
                CommaSheet(activity, "Sheet", CommaSheet.Detent.LARGE).show()
                settle()
                shot("sheet", activity.window)
            }
        }
    }

    private fun page(block: (ComponentActivity, FrameLayout) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            val frame = FrameLayout(activity)
            activity.setContentView(frame)
            settle()
            block(activity, frame)
        }
    }

    private fun shotOf(name: String, window: Window) {
        val picture = shoot(window)
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun settle() = repeat(60) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }

    private fun shoot(window: Window): Bitmap {
        val decor = window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, result)
        return bitmap
    }

    private companion object {
        const val DARK = "en-w402dp-h874dp-port-night-420dpi"
        const val LIGHT = "en-w402dp-h874dp-port-notnight-420dpi"
    }
}
