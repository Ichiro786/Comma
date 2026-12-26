package surf.comma.android.media.picker

import android.Manifest
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaPickerModelTest {
    private val today = LocalDate.of(2026, 3, 10)

    private fun item(id: Long, day: LocalDate = today) = MediaItem(id, Uri.parse("content://media/test/$id"), false, 0,
        day.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli())

    @Test
    fun picksKeepTheirOrderAndStopAtTheLimit() {
        val selection = MediaSelection(2)
        assertTrue(selection.toggle(item(1)))
        assertTrue(selection.toggle(item(2)))
        assertFalse(selection.toggle(item(3)))
        selection.toggle(item(1))
        assertEquals(1, selection.order(item(2)))
        assertEquals(0, selection.order(item(1)))
    }

    @Test
    fun withOneFreeSlotANewPickTakesTheOldOnesPlace() {
        val selection = MediaSelection(1)
        selection.toggle(item(1))
        assertTrue(selection.toggle(item(2)))
        assertEquals(listOf(2L), selection.items.map { it.id })
    }

    @Test
    fun rowsGroupByDayThenMonthWithTheCameraFirst() {
        val items = listOf(item(1), item(2), item(3), item(4), item(5, today.minusDays(1)),
            item(6, LocalDate.of(2026, 1, 20)), item(7, LocalDate.of(2026, 1, 2)))
        val rows = MediaRows(4, camera = true, today, ZoneOffset.UTC).apply { append(items) }
        val shown = shown(rows)
        assertEquals(listOf("TODAY", "camera+[1, 2, 3]", "[4]", "YESTERDAY", "[5]", "MONTH", "[6, 7]"), shown)
    }

    private fun shown(rows: MediaRows) = rows.all().map { row ->
        when (row) {
            is MediaRow.Heading -> row.kind.name
            is MediaRow.Cells -> (if (row.camera) "camera+" else "") + row.items.map { it.id }
        }
    }

    @Test
    fun aGridReadInPagesIsTheOneReadAtOnceAndKeepsTheRowsItHad() {
        val items = (1L..60).map { item(it, today.minusDays(it / 9)) }
        val whole = MediaRows(4, camera = true, today, ZoneOffset.UTC).apply { append(items) }
        for (page in 1..17) {
            val paged = MediaRows(4, camera = true, today, ZoneOffset.UTC)
            for (part in items.chunked(page)) {
                val before = paged.all().toList()
                val change = paged.append(part)
                assertEquals(before.size + change.added, paged.size)
                for (index in before.indices) if (index != change.changed) assertEquals(before[index], paged[index])
            }
            assertEquals("in pages of $page", shown(whole), shown(paged))
        }
        val ids = whole.all().map { it.id }
        assertEquals("every row has an id of its own", ids.size, ids.toSet().size)
    }

    @Test
    fun aSearchedDateIsItsWholeYearMonthOrDay() {
        fun at(day: LocalDate) = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
        assertEquals(at(LocalDate.of(2025, 1, 1)) to at(LocalDate.of(2026, 1, 1)), mediaPeriod("2025", ZoneOffset.UTC))
        assertEquals(at(LocalDate.of(2025, 12, 1)) to at(LocalDate.of(2026, 1, 1)), mediaPeriod("2025-12", ZoneOffset.UTC))
        assertEquals(at(LocalDate.of(2025, 3, 8)) to at(LocalDate.of(2025, 3, 9)), mediaPeriod("2025/3/8", ZoneOffset.UTC))
        assertEquals(null, mediaPeriod("2025-13", ZoneOffset.UTC))
        assertEquals(null, mediaPeriod("IMG-2025", ZoneOffset.UTC))
    }

    @Test
    fun partialAccessIsNotFullAccess() {
        assertEquals(MediaAccess.LIMITED, MediaAccess.of { it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(MediaAccess.FULL, MediaAccess.of { true })
        assertEquals(MediaAccess.NONE, MediaAccess.of { false })
    }
}
