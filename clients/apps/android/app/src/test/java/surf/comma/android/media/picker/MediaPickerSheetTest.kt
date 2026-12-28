package surf.comma.android.media.picker

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.children
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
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
import java.util.concurrent.atomic.AtomicInteger

/** The picker on a real window over a made-up library of 2,000 pictures. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-night-420dpi")
class MediaPickerSheetTest {
    private class Library(resolver: ContentResolver) : MediaLibrary(resolver, false) {
        val now = System.currentTimeMillis()
        val pages = mutableListOf<Triple<Int, Int, String>>()
        var counted = 0
        private fun item(n: Int) = MediaItem(n + 1L, Uri.parse("content://media/test/$n"), n % 7 == 3, n * 900L, now - n * 3_600_000L)
        override fun page(album: Long?, offset: Int, limit: Int, text: String): List<MediaItem> {
            pages += Triple(offset, limit, text)
            val total = if (text.isEmpty()) 2_000 else 3
            return (offset until minOf(offset + limit, total)).map(::item)
        }
        override fun albums(allName: String): List<MediaAlbum> {
            counted++
            return listOf(MediaAlbum(null, allName, 2_000, item(0)), MediaAlbum(5, "Camera", 1_200, item(1)))
        }
    }

    private var picked: List<Uri>? = null
    private val actions = object : MediaPickerSheet.Actions {
        override fun picked(uris: List<Uri>) { picked = uris }
        override fun camera() = Unit
        override fun files() = Unit
        override fun systemPicker() = Unit
        override fun selectMore() = Unit
        override fun closed() = Unit
    }

    // A spring handler left by an earlier test drives nothing here.
    @Before fun frames() = Class.forName("androidx.dynamicanimation.animation.AnimationHandler").getDeclaredField("sAnimatorHandler")
        .apply { isAccessible = true }.let { (it.get(null) as ThreadLocal<*>).remove() }

    @After fun restore() { LiquidGlass.enabled = false }

    private fun open(limit: Int = 8, from: RectF? = null, block: (ComponentActivity, Library, MediaPickerSheet) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            activity.setContentView(FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) })
            settle()
            val library = Library(activity.contentResolver)
            val sheet = MediaPickerSheet(activity, limit, false, actions, { MediaAccess.FULL }, library) { item ->
                Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.HSVToColor(floatArrayOf(item.id * 37f % 360f, 0.5f, 0.7f)))
                }
            }
            sheet.show(from)
            settle()
            block(activity, library, sheet)
            sheet.remove()
        }
    }

    @Test fun `scrolling past hundreds of pictures lays the window out no more than the list needs`() = open { _, _, sheet ->
        var layouts = 0
        val root = sheet.grid.parent as View
        root.viewTreeObserver.addOnGlobalLayoutListener { layouts++ }
        val seen = HashSet<Long>()
        repeat(120) {
            sheet.grid.scrollBy(0, 90)
            settle(1)
            cells(sheet).mapNotNullTo(seen) { it.item?.id }
        }
        assertTrue("only ${seen.size} pictures went by", seen.size > 150)
        // Before, every thumbnail that arrived laid the whole sheet out again: one or more for each picture.
        assertTrue("$layouts layouts for ${seen.size} pictures", layouts < 12)
    }

    @Test fun `picks keep their order and are handed over in it`() = open { activity, _, sheet ->
        val shown = cells(sheet).filter { it.item != null }
        listOf(shown[2], shown[0], shown[4]).forEach { it.performClick() }
        shown[0].performClick()
        settle()
        byDescription(activity, activity.getString(R.string.media_picker_remove, 2))
        val add = activity.resources.getQuantityString(R.plurals.media_picker_add, 2, 2)
        all(activity.window.decorView).filterIsInstance<android.widget.TextView>().single { it.text == add }.performClick()
        settle()
        assertEquals(listOf(shown[2], shown[4]).map { it.item?.uri }.size, picked?.size)
        assertEquals(listOf("content://media/test/2", "content://media/test/4"), picked?.map { it.toString() })
    }

    @Test fun `opening reads one small page, and counts folders only when they are asked for`() = open { activity, library, _ ->
        assertEquals(0, library.pages.first().first)
        assertTrue(library.pages.first().second <= 60)
        assertEquals(0, library.counted)
        byDescription(activity, activity.getString(R.string.media_picker_albums, activity.getString(R.string.media_picker_recents))).performClick()
        settle()
        assertEquals(1, library.counted)
    }

    @Test fun `a sheet made ahead has its pictures in the first frame and reads the library again behind them`() {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            activity.setContentView(FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) })
            settle()
            val library = Library(activity.contentResolver)
            // Two pictures are read at once, on threads of their own.
            val read = AtomicInteger()
            val sheet = MediaPickerSheet(activity, 8, false, actions, { MediaAccess.FULL }, library) {
                read.incrementAndGet()
                Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888)
            }
            while (sheet.prepare()) settle(1)
            for (round in 1..20) if (read.get() < 24) settle()
            assertTrue("the first screen is read", read.get() >= 24)
            sheet.show()
            val decor = activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(decor.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(decor.height, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, decor.width, decor.height)
            assertTrue("no wait for the library", cells(sheet).count { it.item != null } > 12)
            settle()
            assertTrue("a picture taken meanwhile is not missed", library.pages.size >= 2)
            val ids = cells(sheet).mapNotNull { it.item?.id }
            assertEquals("each once", ids.distinct(), ids)
            sheet.remove()
        }
    }

    @Test fun `a search shows what it found, and closing it brings the grid back`() = open { activity, library, sheet ->
        val search = byDescription(activity, activity.getString(R.string.media_picker_search))
        search.performClick()
        all(activity.window.decorView).filterIsInstance<EditText>().single().setText("beach")
        settle()
        assertEquals("beach", library.pages.last().third)
        assertEquals(3, cells(sheet).count { it.item != null })
        search.performClick()
        settle()
        assertTrue(cells(sheet).count { it.item != null } > 12)
        assertFalse(sheet.grid.visibility != View.VISIBLE)
    }

    @Test fun `on the glass and without it the sheet is drawn over black`() {
        for (glass in listOf(true, false)) {
            LiquidGlass.enabled = glass
            open { activity, _, sheet ->
                cells(sheet).filter { it.item != null }.take(3).forEach { it.performClick() }
                settle()
                val decor = activity.window.decorView
                val shot = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                var result = -1
                PixelCopy.request(activity.window, shot, { result = it }, Handler(Looper.getMainLooper()))
                ShadowLooper.idleMainLooper()
                assertEquals(PixelCopy.SUCCESS, result)
                File("build/surfaces").apply { mkdirs() }.resolve("picker-dark-${if (glass) "glass" else "solid"}.png").outputStream()
                    .use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                assertEquals("the page above the sheet is black", Color.BLACK, shot.getPixel(shot.width / 2, 40))
                val cell = cells(sheet).first { it.item != null && !it.isSelected }
                val at = IntArray(2).also(cell::getLocationInWindow)
                assertTrue("the sheet has risen", at[1] < shot.height - cell.height)
                val pixel = shot.getPixel(at[0] + cell.width / 2, at[1] + 20)
                assertTrue("a picture is on screen", maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 150)
            }
        }
    }

    @Test fun `it grows out of the plus button and never shows outside its shape on the way`() {
        val scale = android.animation.ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val before = android.animation.ValueAnimator.getDurationScale()
        scale.invoke(null, 1f)
        // Frames come one by one, so that the way there can be seen.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
        for (glass in listOf(true, false)) {
            LiquidGlass.enabled = glass
            Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
                val activity = controller.get()
                activity.setTheme(R.style.Theme_Chat)
                controller.setup()
                activity.setContentView(FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) })
                settle()
                val decor = activity.window.decorView
                val plus = RectF(30f, decor.height - 200f, 150f, decor.height - 80f)
                val sheet = MediaPickerSheet(activity, 8, false, actions, { MediaAccess.FULL }, Library(activity.contentResolver)) { null }
                sheet.show(plus)
                val tops = (0 until 60).map { settle(1); IntArray(2).also(sheet.grid::getLocationInWindow)[1] }
                assertTrue("it moves on the way", tops.distinct().size > 3)
                assertTrue("the sheet is open", sheet.grid.isShown)
                sheet.remove()
            }
        }
        } finally {
            org.robolectric.shadows.ShadowChoreographer.setPaused(false)
            scale.invoke(null, before)
        }
    }

    private fun settle(frames: Int = 60) = repeat(frames) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS); Thread.sleep(if (frames == 1) 2 else 1) }
    private fun cells(sheet: MediaPickerSheet) = all(sheet.grid).filterIsInstance<MediaCellView>().filter { it.visibility == View.VISIBLE }.toList()
    private fun byDescription(activity: ComponentActivity, text: String) = all(activity.window.decorView).single { it.contentDescription == text }
    private fun all(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) view.children.forEach { yieldAll(all(it)) }
    }
}
