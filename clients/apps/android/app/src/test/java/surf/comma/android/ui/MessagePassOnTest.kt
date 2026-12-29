package surf.comma.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagePassOnTest {
    @Test
    fun longTextIsReadInPiecesThatKeepEveryWord() {
        val text = "One sentence here. Another one follows it. And a third to end."
        val parts = ReadAloud.chunks(text, 30)
        assertTrue(parts.all { it.length <= 30 })
        assertEquals(text, parts.joinToString(" "))
    }
}
