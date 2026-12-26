package surf.comma.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EmojiCatalogTest {
    private val catalog = File("src/main/assets/emoji/emoji.tsv").useLines { EmojiCatalog.parse(it) { true } }

    @Test fun `every group is there, and each emoji once`() {
        val all = catalog.groups.flatten().map { it.text }
        assertEquals(9, catalog.groups.size)
        assertTrue(all.size > 1_800)
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun `it is searched in English and Chinese`() {
        assertTrue("👍" in catalog.search("thumbs up").map { it.text })
        assertTrue("👍" in catalog.search("赞").map { it.text })
        assertTrue(catalog.search("no such thing here").isEmpty())
        assertTrue(catalog.search("  ").isEmpty())
    }

    @Test fun `an emoji the phone cannot draw is left out`() {
        val some = EmojiCatalog.parse(sequenceOf("#0", "😀\t嘿\tgrin\tgrin", "🫪\t新\tnew\tnew")) { it == "😀" }
        assertEquals(listOf("😀"), some.groups.single().map { it.text })
    }
}
