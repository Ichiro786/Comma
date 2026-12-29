package surf.comma.android.ui.theme

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.CommaApplication
import surf.comma.android.R
import surf.comma.android.chat.demo.ChatBubblesDemoActivity
import surf.comma.android.settings.ColorsPage
import surf.comma.android.settings.desktop.DesktopHarness
import surf.comma.android.settings.desktop.desktopContext
import surf.comma.android.ui.widget.LiquidGlass
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-port-night-420dpi")
class AppAccentTest {
    private val app = RuntimeEnvironment.getApplication() as CommaApplication
    private val h = DesktopHarness()

    @After fun restore() {
        AppAccent.set(app, AccentChoice())
        LiquidGlass.enabled = false
        h.owner.cancel()
    }

    @Test fun `whatever colour is picked, words on it and in it can be read`() {
        val picks = listOf(0, 40, 90, 160, 215, 255).let { steps -> steps.flatMap { r -> steps.flatMap { g -> steps.map { b -> Color.rgb(r, g, b) } } } }
        for (accent in picks) for (night in listOf(true, false)) {
            val page = if (night) Color.BLACK else Color.WHITE
            val name = "#%06X night=$night".format(accent and 0xFFFFFF)
            val tokens = AccentPalette.tokens(accent, null, agent = true, night)
            fun of(id: Int) = tokens.getValue(id)
            assertTrue("$name button", contrast(Color.WHITE, of(R.color.token_bg_brand_solid)) >= 4.45)
            assertTrue("$name button on the page", contrast(of(R.color.token_bg_brand_solid), page) >= 3)
            assertTrue("$name own words", contrast(of(R.color.token_bubble_user_text), of(R.color.token_bubble_user)) >= 4.45)
            assertTrue("$name link", contrast(of(R.color.token_markdown_text_link), page) >= 4.45)
            assertTrue("$name badge", contrast(of(R.color.token_inbox_badge_brand_fg), of(R.color.token_inbox_badge_brand_bg)) >= 4.45)
            val words = if (night) Color.rgb(0xF5, 0xF5, 0xF5) else Color.rgb(0x1A, 0x1B, 0x1E)
            assertTrue("$name agent's words", contrast(words, of(R.color.token_markdown_bg_message)) >= 7)
            val bubble = AccentPalette.bubble(accent, accent, night)
            assertTrue("$name picked bubble", contrast(bubble.text, bubble.fill) >= 4.45)
            assertTrue("$name picked bubble on the page", contrast(bubble.fill, page) >= 1.35)
        }
    }

    @Test fun `a colour that already reads is kept as it was picked`() {
        val picked = Color.rgb(0x7A, 0x3F, 0xF2)
        assertEquals(picked, AccentPalette.bubble(picked, picked, night = true).fill)
        assertFalse(Color.YELLOW == AccentPalette.fill(Color.YELLOW))
    }

    @Test fun `an applied accent reaches every screen in both modes and leaves the page black`() {
        val picked = Color.rgb(0xC2, 0x35, 0x8F)
        val plain = app.getColor(R.color.token_bg_brand_solid)
        AppAccent.set(app, AccentChoice(AccentSource.PICKED, picked, agent = true))
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            controller.setup()
            val activity = controller.get()
            val night = AccentPalette.tokens(picked, null, agent = true, night = true)
            night.forEach { (id, color) -> assertEquals(activity.resources.getResourceEntryName(id), color, activity.getColor(id)) }
            assertEquals(Color.BLACK, activity.getColor(R.color.token_bg_primary))
            val day = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                uiMode = Configuration.UI_MODE_NIGHT_NO or Configuration.UI_MODE_TYPE_NORMAL
            })
            AccentPalette.tokens(picked, null, agent = true, night = false)
                .forEach { (id, color) -> assertEquals(day.resources.getResourceEntryName(id), color, day.getColor(id)) }
        }
        AppAccent.set(app, AccentChoice())
        assertEquals(plain, app.getColor(R.color.token_bg_brand_solid))
    }

    @Config(sdk = [35], qualifiers = "+notnight")
    @Test fun `selected text in a plain field takes the accent`() {
        AppAccent.set(app, AccentChoice(AccentSource.PICKED, Color.rgb(0xC2, 0x35, 0x8F)))
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            controller.get().setTheme(R.style.Theme_Chat)
            controller.setup()
            val activity = controller.get()
            assertEquals(ColorUtils.setAlphaComponent(activity.getColor(R.color.token_bg_brand_solid), 0xFF),
                ColorUtils.setAlphaComponent(android.widget.EditText(activity).highlightColor, 0xFF))
        }
    }

    @Test fun `another wallpaper changes the colours of the app as it runs, and the screen in front is made again`() {
        LiquidGlass.enabled = true
        AppAccent.set(app, AccentChoice(AccentSource.DEVICE))
        Robolectric.buildActivity(ChatBubblesDemoActivity::class.java, Intent().putExtra("night", true)).use { controller ->
            controller.setup()
            settle()
            shot(controller.get(), "chat-device-dark")
            val before = controller.get().getColor(R.color.token_bubble_user)
            // The system's colours after a red wallpaper, laid over the framework's as the system itself does.
            val red = Color.rgb(0xB0, 0x40, 0x40)
            val wallpaper = mapOf(android.R.color.system_accent1_500 to red)
            val loader = android.content.res.loader.ResourcesLoader().apply { addProvider(ColorTable.provider(app.cacheDir, wallpaper, wallpaper)) }
            app.resources.addLoaders(loader)
            try {
                app.onConfigurationChanged(app.resources.configuration)
                val after = controller.get().getColor(R.color.token_bubble_user)
                assertFalse(before == after)
                assertEquals(AccentPalette.fill(red), after)
                val old = controller.get()
                controller.pause().resume()
                settle()
                assertTrue("made again", old.isDestroyed || old !== controller.get() || old.isChangingConfigurations)
            } finally { app.resources.removeLoaders(loader) }
        }
        AppAccent.set(app, AccentChoice(AccentSource.PICKED, Color.rgb(0xB0, 0x40, 0x40)))
        for (night in listOf(true, false)) Robolectric.buildActivity(ChatBubblesDemoActivity::class.java, Intent().putExtra("night", night)).use { controller ->
            controller.setup()
            settle()
            shot(controller.get(), "chat-red-${if (night) "dark" else "light"}")
        }
    }

    @Test fun `the colours are tried in the preview and applied only when asked`() {
        LiquidGlass.enabled = true
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            val ctx = desktopContext(activity, h)
            val page = ColorsPage(ctx)
            activity.setContentView(FrameLayout(activity).apply { addView(page.view) })
            settle()
            val apply = page.view.findViewById<View>(R.id.colors_apply)
            assertFalse(apply.isEnabled)
            shot(activity, "colors-comma-dark")
            page.view.findViewById<View>(R.id.colors_device).performClick()
            settle()
            assertTrue(apply.isEnabled)
            assertEquals(AccentSource.COMMA, ctx.local.state.value.accent.source)
            shot(activity, "colors-device-dark")
            page.view.findViewById<View>(R.id.colors_bubble_follow).performClick()
            settle()
            shot(activity, "colors-bubble-dark")
            apply.performClick()
            settle()
            assertEquals(AccentSource.DEVICE, ctx.local.state.value.accent.source)
            assertTrue(ctx.local.state.value.accent.bubble != null)
            assertFalse(apply.isEnabled)
        }
    }

    @Test fun `a chat in a picked colour`() {
        AppAccent.set(app, AccentChoice(AccentSource.PICKED, Color.rgb(0x00, 0x80, 0x6B), agent = true))
        LiquidGlass.enabled = true
        Robolectric.buildActivity(ChatBubblesDemoActivity::class.java, Intent().putExtra("night", true)).use { controller ->
            controller.setup()
            settle()
            shot(controller.get(), "chat-accent-dark")
        }
    }

    private fun contrast(a: Int, b: Int) = ColorUtils.calculateContrast(a, b)
    private fun settle() = repeat(40) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
    private fun shot(activity: android.app.Activity, name: String) {
        val decor = activity.window.decorView
        val picture = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(activity.window, picture, {}, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
