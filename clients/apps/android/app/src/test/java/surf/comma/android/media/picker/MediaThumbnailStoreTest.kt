package surf.comma.android.media.picker

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.CancellationSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MediaThumbnailStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private var reads = 0
    private fun store() = MediaThumbnailStore(100, folder.root) { _, _ ->
        reads++
        Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 40, 40)); setHasAlpha(false) }
    }
    private fun item(id: Long, version: Long = 1) = MediaItem(id, Uri.parse("content://media/test/$id"), false, 0, 0, version = version)

    @Test fun `a picture read once is there at the next opening, and after the app was gone`() {
        val first = store()
        val picture = first.read(item(1), CancellationSignal())!!
        assertEquals("no more pixels than the cell shows", 100 to 100, picture.width to picture.height)
        assertNotNull(first.picture(item(1)))
        first.read(item(1), CancellationSignal())
        assertEquals(1, reads)
        val again = store().read(item(1), CancellationSignal())!!
        assertEquals("from its file", 1, reads)
        assertEquals(100, again.width)
    }

    @Test fun `an edited picture is read again`() {
        val store = store()
        store.read(item(1), CancellationSignal())
        assertNull(store.picture(item(1, version = 2)))
        store.read(item(1, version = 2), CancellationSignal())
        assertEquals(2, reads)
    }

    @Test fun `a glance outlives the pictures and looks like them`() {
        val store = store()
        store.prepare(item(1), CancellationSignal())
        assertNull("it takes no room among them", store.picture(item(1)))
        store.trim()
        val glance = store.glance(item(1))!!
        assertTrue(glance.width < 20)
        assertTrue(Color.red(glance.getPixel(5, 5)) > 170 && Color.green(glance.getPixel(5, 5)) < 70)
    }
}
