package surf.comma.android.media.picker

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One row of the grid: a date heading, or up to [columns] cells. */
internal sealed interface MediaRow {
    data class Heading(val day: LocalDate, val kind: Kind) : MediaRow {
        enum class Kind { TODAY, YESTERDAY, MONTH }
    }

    /** [camera] puts the camera tile before the row's items. */
    data class Cells(val items: List<MediaItem>, val camera: Boolean = false) : MediaRow
}

/**
 * The grid's rows: the newest under Today and Yesterday, older ones by month. The camera tile, when [camera], opens
 * the first row.
 */
internal fun mediaRows(
    items: List<MediaItem>,
    columns: Int,
    camera: Boolean,
    today: LocalDate,
    zone: ZoneId,
): List<MediaRow> {
    val rows = ArrayList<MediaRow>()
    val groups = items.groupByTo(LinkedHashMap()) { item ->
        val day = Instant.ofEpochMilli(item.takenAt).atZone(zone).toLocalDate()
        when (day) {
            today -> MediaRow.Heading(day, MediaRow.Heading.Kind.TODAY)
            today.minusDays(1) -> MediaRow.Heading(day, MediaRow.Heading.Kind.YESTERDAY)
            else -> MediaRow.Heading(day.withDayOfMonth(1), MediaRow.Heading.Kind.MONTH)
        }
    }
    var tile = camera
    if (tile && groups.isEmpty()) rows += MediaRow.Cells(emptyList(), camera = true)
    for ((heading, group) in groups) {
        rows += heading
        var from = 0
        while (from < group.size) {
            val room = if (tile) columns - 1 else columns
            rows += MediaRow.Cells(group.subList(from, minOf(from + room, group.size)).toList(), camera = tile)
            from += room
            tile = false
        }
    }
    return rows
}
