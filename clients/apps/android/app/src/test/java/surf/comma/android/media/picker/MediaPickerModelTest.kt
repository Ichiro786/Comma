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
        val rows = mediaRows(items, 4, camera = true, today, ZoneOffset.UTC)
        val shown = rows.map { row ->
            when (row) {
                is MediaRow.Heading -> row.kind.name
                is MediaRow.Cells -> (if (row.camera) "camera+" else "") + row.items.map { it.id }
            }
        }
        assertEquals(listOf("TODAY", "camera+[1, 2, 3]", "[4]", "YESTERDAY", "[5]", "MONTH", "[6, 7]"), shown)
    }

    @Test
    fun partialAccessIsNotFullAccess() {
        assertEquals(MediaAccess.LIMITED, MediaAccess.of { it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(MediaAccess.FULL, MediaAccess.of { true })
        assertEquals(MediaAccess.NONE, MediaAccess.of { false })
    }
}
