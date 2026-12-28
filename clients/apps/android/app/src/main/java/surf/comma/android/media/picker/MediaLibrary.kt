package surf.comma.android.media.picker

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** A photo or video on the device. */
internal data class MediaItem(
    val id: Long,
    val uri: Uri,
    val video: Boolean,
    val durationMillis: Long,
    /** When it was taken, else when it was added, in Unix milliseconds. */
    val takenAt: Long,
    /** When it reached the device, in Unix milliseconds: the order the grid is in. */
    val addedAt: Long = takenAt,
    /** When its file last changed, in Unix seconds: an edited picture is another one. */
    val version: Long = 0,
) {
    /** Tells its picture from every other, and from what it was before an edit. */
    val key: Long get() = id xor (version shl 32)
}

/** A folder of the device's media; [id] null is all of it. */
internal data class MediaAlbum(val id: Long?, val name: String, val count: Int, val cover: MediaItem?)

/** How much of the device's media the person has let the app read. */
internal enum class MediaAccess {
    FULL,
    /** Only what the person selected in the system's dialog (Android 14 and later). */
    LIMITED,
    NONE,
    ;

    companion object {
        val PERMISSIONS = arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )

        fun of(granted: (String) -> Boolean): MediaAccess = when {
            granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) -> FULL
            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> LIMITED
            else -> NONE
        }

        fun of(context: Context): MediaAccess =
            of { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}

/** Reads the device's photos and videos from MediaStore. Every call blocks: run it off the main thread. */
internal open class MediaLibrary(private val resolver: ContentResolver, private val imagesOnly: Boolean) {
    private val source: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** [limit] items of [album] from [offset], newest first; with [text], those whose name, folder or date has it. */
    open fun page(album: Long?, offset: Int, limit: Int, text: String = ""): List<MediaItem> {
        val args = query(album, text).apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
        }
        val items = ArrayList<MediaItem>(limit)
        resolver.query(source, COLUMNS, args, null)?.use { cursor ->
            while (cursor.moveToNext()) items += read(cursor)
        }
        return items
    }

    /** All media first (named [allName]), then each folder by its newest item. */
    open fun albums(allName: String): List<MediaAlbum> {
        val counts = LinkedHashMap<Long, Int>()
        val names = HashMap<Long, String>()
        val covers = HashMap<Long, MediaItem>()
        var total = 0
        var first: MediaItem? = null
        resolver.query(source, COLUMNS, query(null, ""), null)?.use { cursor ->
            val bucket = cursor.getColumnIndex(FileColumns.BUCKET_ID)
            val name = cursor.getColumnIndex(FileColumns.BUCKET_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                total++
                if (first == null) first = read(cursor)
                if (bucket < 0 || cursor.isNull(bucket)) continue
                val id = cursor.getLong(bucket)
                counts[id] = (counts[id] ?: 0) + 1
                if (id !in covers) {
                    covers[id] = read(cursor)
                    names[id] = if (name < 0) "" else cursor.getString(name).orEmpty()
                }
            }
        }
        return listOf(MediaAlbum(null, allName, total, first)) +
            counts.map { (id, count) -> MediaAlbum(id, names[id].orEmpty(), count, covers[id]) }
    }

    private fun query(album: Long?, text: String): Bundle {
        val image = FileColumns.MEDIA_TYPE_IMAGE
        val video = FileColumns.MEDIA_TYPE_VIDEO
        var selection = if (imagesOnly) "${FileColumns.MEDIA_TYPE} = $image"
            else "${FileColumns.MEDIA_TYPE} IN ($image, $video)"
        if (album != null) selection += " AND ${FileColumns.BUCKET_ID} = $album"
        val words = text.trim()
        val matches = ArrayList<String>()
        if (words.isNotEmpty()) {
            val like = "%" + words.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            var found = "${FileColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\' OR ${FileColumns.BUCKET_DISPLAY_NAME} LIKE ? ESCAPE '\\'"
            matches += like
            matches += like
            mediaPeriod(words, ZoneId.systemDefault())?.let { (from, until) ->
                found += " OR (${FileColumns.DATE_ADDED} >= $from AND ${FileColumns.DATE_ADDED} < $until)"
            }
            selection += " AND ($found)"
        }
        return Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            if (matches.isNotEmpty()) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, matches.toTypedArray())
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${FileColumns.DATE_ADDED} DESC, ${FileColumns._ID} DESC")
        }
    }

    private fun read(cursor: Cursor): MediaItem {
        fun long(column: String): Long = cursor.getColumnIndex(column).let { if (it < 0 || cursor.isNull(it)) 0 else cursor.getLong(it) }
        val id = long(FileColumns._ID)
        val video = long(FileColumns.MEDIA_TYPE).toInt() == FileColumns.MEDIA_TYPE_VIDEO
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val taken = long(FileColumns.DATE_TAKEN)
        val added = long(FileColumns.DATE_ADDED) * 1000
        return MediaItem(id, ContentUris.withAppendedId(collection, id), video, long(FileColumns.DURATION),
            if (taken > 0) taken else added, added, long(FileColumns.DATE_MODIFIED))
    }

    private companion object {
        val COLUMNS = arrayOf(
            FileColumns._ID, FileColumns.MEDIA_TYPE, FileColumns.DURATION, FileColumns.DATE_TAKEN,
            FileColumns.DATE_ADDED, FileColumns.DATE_MODIFIED, FileColumns.BUCKET_ID, FileColumns.BUCKET_DISPLAY_NAME,
        )
    }
}

/** The Unix seconds a searched year, month or day ("2025", "2025-03", "2025/3/8") runs from and until; null for other text. */
internal fun mediaPeriod(text: String, zone: ZoneId): Pair<Long, Long>? {
    val parts = text.split('-', '/', '.').map { it.toIntOrNull() ?: return null }
    if (parts.size > 3 || parts[0] !in 1970..2999) return null
    val (from, until) = runCatching {
        when (parts.size) {
            1 -> LocalDate.of(parts[0], 1, 1).let { it to it.plusYears(1) }
            2 -> YearMonth.of(parts[0], parts[1]).atDay(1).let { it to it.plusMonths(1) }
            else -> LocalDate.of(parts[0], parts[1], parts[2]).let { it to it.plusDays(1) }
        }
    }.getOrNull() ?: return null
    return from.atStartOfDay(zone).toEpochSecond() to until.atStartOfDay(zone).toEpochSecond()
}
