package surf.comma.android.entry

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedContentTest {
    private val app = "surf.comma.android.dev"

    private fun send(uri: String) = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))

    @Test
    fun anotherAppsFileAndTextAreTaken() {
        val content = SharedContent.of(send("content://media.example/1").putExtra(Intent.EXTRA_TEXT, " look "), app)
        assertEquals(SharedContent("look", listOf(Uri.parse("content://media.example/1"))), content)
    }

    @Test
    fun theAppsOwnFilesCannotBeSharedBackIn() {
        for (uri in listOf("file:///data/data/$app/files/x", "content://$app.files/x", "content://0@$app.composer/x")) {
            assertNull(uri, SharedContent.of(send(uri), app))
        }
    }

    @Test
    fun anIntentThatIsNotAShareIsIgnored() {
        assertNull(SharedContent.of(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, "x"), app))
    }
}
