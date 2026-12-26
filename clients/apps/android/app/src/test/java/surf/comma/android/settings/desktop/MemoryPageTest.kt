package surf.comma.android.settings.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryPageTest {
    private fun statement(id: String, text: String) = MemoryStatement(id, text, byOwner = false, pinned = false, notedAt = null)

    @Test
    fun aSearchKeepsTheStatementsWithEveryWord() {
        val all = listOf(statement("s1", "Prefers short answers"), statement("s2", "Works in Berlin"),
            statement("s3", "Short meetings in Berlin"))
        assertEquals(listOf("s3"), matching(all, " berlin SHORT ").map { it.id })
        assertEquals(listOf("s1", "s2", "s3"), matching(all, "").map { it.id })
    }
}
