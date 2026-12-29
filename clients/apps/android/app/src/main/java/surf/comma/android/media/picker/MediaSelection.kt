package surf.comma.android.media.picker

/**
 * The items picked, in the order they were picked, never more than [limit]. With one free slot a new pick takes the
 * old one's place, as the system picker's single choice does.
 */
internal class MediaSelection(val limit: Int) {
    private val picked = LinkedHashMap<Long, MediaItem>()

    val items: List<MediaItem> get() = picked.values.toList()
    val size: Int get() = picked.size

    /** The item's place in the order, from 1; 0 while it is not picked. */
    fun order(item: MediaItem): Int = picked.keys.indexOf(item.id) + 1

    /** Picks or unpicks [item]; false when the limit is reached and nothing changed. */
    fun toggle(item: MediaItem): Boolean {
        if (picked.remove(item.id) != null) return true
        if (picked.size >= limit) {
            if (limit != 1) return false
            picked.clear()
        }
        picked[item.id] = item
        return true
    }
}
