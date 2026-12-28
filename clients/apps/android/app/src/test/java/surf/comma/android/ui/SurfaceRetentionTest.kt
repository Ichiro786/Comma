package surf.comma.android.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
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
import surf.comma.android.media.picker.MediaAccess
import surf.comma.android.media.picker.MediaAlbum
import surf.comma.android.media.picker.MediaItem
import surf.comma.android.media.picker.MediaLibrary
import surf.comma.android.media.picker.MediaPickerSheet
import surf.comma.android.settings.ChoiceMenu
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.ui.widget.LiquidGlass
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/** Opening and closing the same surfaces over and over must leave nothing of them behind, and their page as it was. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h880dp-night-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SurfaceRetentionTest {
    // A spring handler left by an earlier test drives nothing here.
    @Before fun frames() = Class.forName("androidx.dynamicanimation.animation.AnimationHandler").getDeclaredField("sAnimatorHandler")
        .apply { isAccessible = true }.let { (it.get(null) as ThreadLocal<*>).remove() }

    @After fun restore() { LiquidGlass.enabled = false }

    private fun settle(frames: Int = 60) = repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }

    private fun heap(): Long {
        repeat(6) { System.gc(); System.runFinalization(); Thread.sleep(20) }
        return Runtime.getRuntime().run { totalMemory() - freeMemory() }
    }

    private class Library(resolver: android.content.ContentResolver) : MediaLibrary(resolver, false) {
        override fun page(album: Long?, offset: Int, limit: Int, text: String) = (offset until minOf(offset + limit, 400))
            .map { MediaItem(it + 1L, Uri.parse("content://media/test/$it"), false, 0, 1_700_000_000_000 - it * 3_600_000L) }
        override fun albums(allName: String) = listOf(MediaAlbum(null, allName, 400, page(null, 0, 1, "").first()))
    }

    private val ignored = object : MediaPickerSheet.Actions {
        override fun picked(uris: List<Uri>) = Unit
        override fun camera() = Unit
        override fun files() = Unit
        override fun systemPicker() = Unit
        override fun selectMore() = Unit
        override fun closed() = Unit
    }

    private fun cycles(name: String, turn: (ComponentActivity, View) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            LiquidGlass.enabled = true
            val anchor = TextView(activity).apply { text = "Open" }
            activity.setContentView(FrameLayout(activity).apply {
                setBackgroundColor(Color.BLACK)
                addView(anchor, FrameLayout.LayoutParams(200, 96))
            })
            settle()
            val decor = activity.window.decorView as ViewGroup
            val children = decor.childCount
            // The first turns fill what is kept on purpose: fonts, shaders, the thumbnail store.
            repeat(3) { turn(activity, anchor) }
            val before = heap()
            val gone = ArrayList<WeakReference<View>>()
            val seen = object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) { gone += WeakReference(child) }
                override fun onChildViewRemoved(parent: View, child: View) = Unit
            }
            decor.setOnHierarchyChangeListener(seen)
            repeat(20) { turn(activity, anchor) }
            decor.setOnHierarchyChangeListener(null)
            settle()
            val after = heap()
            println("retention $name: ${gone.size} opened, ${gone.count { it.get() != null }} left, " +
                "heap ${before / 1024} KB before, ${after / 1024} KB after 20")
            assertEquals("the window is as it was", children, decor.childCount)
            assertTrue("$name was never in the window", gone.size >= 20)
            // The one closed last may still be named by the toolkit's own caches (accessibility, input).
            assertTrue("${gone.count { it.get() != null }} of ${gone.size} are still held", gone.count { it.get() != null } <= 1)
        }
    }

    @Test fun `twenty menus`() = cycles("menu") { _, anchor ->
        ChoiceMenu.show(anchor, listOf("One", "Two", "Three"), 0) {}
        settle()
        val decor = anchor.rootView as ViewGroup
        decor.getChildAt(decor.childCount - 1).performClick()
        settle()
    }

    @Test fun `twenty dialogs`() = cycles("dialog") { activity, _ ->
        val dialog = ConfirmDialog(activity, "Delete this chat?", "Its messages go from every device.", "Delete", destructive = true) {}
        dialog.show()
        settle()
        dialog.dismiss()
        settle()
    }

    @Test fun `twenty pickers`() = cycles("picker") { activity, _ ->
        val sheet = MediaPickerSheet(activity, 8, false, ignored, { MediaAccess.FULL }, Library(activity.contentResolver)) {
            Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.HSVToColor(floatArrayOf(it.id * 37f % 360f, .5f, .7f))) }
        }
        sheet.show()
        settle()
        repeat(5) { sheet.grid.scrollBy(0, 400); settle(2) }
        sheet.dismiss()
        settle(90)
    }
}
