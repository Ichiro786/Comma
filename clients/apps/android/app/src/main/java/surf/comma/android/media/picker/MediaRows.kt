package surf.comma.android.media.picker

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One row of the grid: a date heading, or up to a line of cells. */
internal sealed interface MediaRow {
    /** Stays the same while the grid grows, so its view is kept. */
    val id: Long

    data class Heading(val day: LocalDate, val kind: Kind) : MediaRow {
        enum class Kind { TODAY, YESTERDAY, MONTH }

        override val id: Long get() = -(day.toEpochDay() * Kind.entries.size + kind.ordinal) - 2
    }

    /** [camera] puts the camera tile before the row's items. */
    data class Cells(val items: List<MediaItem>, val camera: Boolean = false) : MediaRow {
        override val id: Long get() = if (camera) -1 else items.first().id
    }
}

/**
 * The grid's rows: the newest under Today and Yesterday, older ones by month, by when they reached the device, which
 * is the order they are read in. The camera tile, when [camera], opens the first row. A page read later is
 * [append]ed: rows already there stay as they are, but for a last one with room left.
 */
internal class MediaRows(
    private val columns: Int,
    private val camera: Boolean,
    private val today: LocalDate,
    private val zone: ZoneId,
) {
    private val rows = ArrayList<MediaRow>()
    private var heading: MediaRow.Heading? = null

    val size: Int get() = rows.size
    operator fun get(index: Int): MediaRow = rows[index]
    fun all(): List<MediaRow> = rows

    init {
        if (camera) rows += MediaRow.Cells(emptyList(), camera = true)
    }

    /** What [append] did: the row it filled up or replaced (-1 for none), and how many it added at the end. */
    data class Change(val changed: Int, val added: Int)

    fun append(items: List<MediaItem>): Change {
        if (items.isEmpty()) return Change(-1, 0)
        var changed = -1
        val before = rows.size
        var from = 0
        if (heading == null && camera) {
            // The tile alone gives way to the first group's heading, then opens its first row.
            rows.clear()
            changed = 0
        } else if (heading != null) {
            val last = rows.last() as MediaRow.Cells
            val room = columns - last.items.size - if (last.camera) 1 else 0
            while (from < items.size && from < room && headingOf(items[from]) == heading) from++
            if (from > 0) {
                rows[rows.size - 1] = last.copy(items = last.items + items.subList(0, from))
                changed = rows.size - 1
            }
        }
        while (from < items.size) {
            val group = headingOf(items[from])
            val opens = heading == null && camera
            if (group != heading) {
                heading = group
                rows += group
            }
            val room = if (opens) columns - 1 else columns
            var to = from
            while (to < items.size && to - from < room && headingOf(items[to]) == group) to++
            rows += MediaRow.Cells(items.subList(from, to).toList(), camera = opens)
            from = to
        }
        return Change(changed, rows.size - before)
    }

    private fun headingOf(item: MediaItem): MediaRow.Heading {
        val day = Instant.ofEpochMilli(item.addedAt).atZone(zone).toLocalDate()
        return when (day) {
            today -> MediaRow.Heading(day, MediaRow.Heading.Kind.TODAY)
            today.minusDays(1) -> MediaRow.Heading(day, MediaRow.Heading.Kind.YESTERDAY)
            else -> MediaRow.Heading(day.withDayOfMonth(1), MediaRow.Heading.Kind.MONTH)
        }
    }
}
