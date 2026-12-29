package surf.comma.android.media.picker

import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.min

/**
 * The grid's small pictures, kept from one opening to the next. A picture is cut to the square its cell shows and to
 * no more pixels than that, so a few screens of them fit in memory and a second opening has them at once; the rest
 * come from files of their own. Of every picture seen it also keeps a [glance], a few pixels across, for a cell that
 * flies past before its picture is read. Every read blocks: call from off the main thread.
 */
internal class MediaThumbnailStore(
    private val sizePx: Int,
    /** Where the files are; null keeps none. */
    private val folder: File?,
    /** Reads one picture from the device's library, at about [sizePx]; blocks. */
    private val source: (MediaItem, CancellationSignal) -> Bitmap?,
) {
    private val pictures = object : LruCache<Long, Bitmap>(PICTURES_KB) {
        override fun sizeOf(key: Long, value: Bitmap) = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val glances = LruCache<Long, Bitmap>(GLANCES)

    fun picture(item: MediaItem): Bitmap? = pictures[item.key]
    fun glance(item: MediaItem): Bitmap? = glances[item.key]

    /** [item]'s picture from memory, its file or the library, or null when there is none. */
    fun read(item: MediaItem, signal: CancellationSignal): Bitmap? = pictures[item.key] ?: load(item, signal)?.let { cut ->
        // On the GPU's side already, and gone from the heap's.
        val kept = (if (folder != null) runCatching { cut.copy(Bitmap.Config.HARDWARE, false) }.getOrNull() else null) ?: cut
        if (kept === cut) cut.prepareToDraw()
        pictures.put(item.key, kept)
        kept
    }

    /** Has [item]'s glance and file ready, without taking room among the pictures. */
    fun prepare(item: MediaItem, signal: CancellationSignal) {
        if (glances[item.key] == null) load(item, signal)
    }

    private fun load(item: MediaItem, signal: CancellationSignal): Bitmap? {
        val file = folder?.let { File(it, "${item.id}-${item.version}") }
        val saved = file?.takeIf(File::exists)?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
        val cut = saved ?: runCatching { source(item, signal) }.getOrNull()?.let(::cut) ?: return null
        if (glances[item.key] == null) glances.put(item.key, cut.scale(GLANCE * 4, GLANCE * 4).scale(GLANCE, GLANCE).also(Bitmap::prepareToDraw))
        if (saved == null && file != null) runCatching {
            // Under another name until it is whole, so a half-written picture is never read.
            val part = File(file.path + PART)
            part.outputStream().use { cut.compress(if (cut.hasAlpha()) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG, QUALITY, it) }
            part.renameTo(file)
        }
        return cut
    }

    /** The middle square of [picture], at the cell's own size. */
    private fun cut(picture: Bitmap): Bitmap {
        val side = min(picture.width, picture.height)
        val size = min(side, sizePx)
        val left = (picture.width - side) / 2
        val top = (picture.height - side) / 2
        return createBitmap(size, size).also {
            it.setHasAlpha(picture.hasAlpha())
            Canvas(it).drawBitmap(picture, Rect(left, top, left + side, top + side), Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }

    /** Gives back the pictures' memory; the glances are small and stay. */
    fun trim() = pictures.evictAll()

    /** Drops the oldest files past [FILES]. */
    fun tidy() {
        val files = folder?.listFiles() ?: return
        if (files.size > FILES) files.sortedByDescending(File::lastModified).drop(FILES * 3 / 4).forEach(File::delete)
    }

    companion object {
        /** About ten screens of cells. */
        private const val PICTURES_KB = 96 * 1024
        private const val GLANCES = 6_000
        private const val GLANCE = 10
        private const val FILES = 2_000
        private const val QUALITY = 88
        private const val PART = ".part"
        private const val FOLDER = "media-thumbnails"
        private var shared: MediaThumbnailStore? = null

        /** The app's own store for cells of [sizePx]. */
        fun of(context: Context, sizePx: Int): MediaThumbnailStore {
            shared?.takeIf { it.sizePx == sizePx }?.let { return it }
            val app = context.applicationContext
            val resolver: ContentResolver = app.contentResolver
            val folder = File(app.cacheDir, "$FOLDER/$sizePx")
            val made = MediaThumbnailStore(sizePx, folder) { item, signal -> resolver.loadThumbnail(item.uri, Size(sizePx, sizePx), signal) }
            if (shared == null) app.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) shared?.trim() }
                override fun onConfigurationChanged(newConfig: Configuration) = Unit
                @Deprecated("Deprecated in Java")
                override fun onLowMemory() { shared?.trim() }
            })
            shared = made
            CoroutineScope(Dispatchers.IO).launch {
                folder.mkdirs()
                made.tidy()
            }
            return made
        }

        /** The person took the app's access back: nothing of their library stays. Blocks. */
        fun forget(context: Context) {
            shared?.run { trim(); glances.evictAll() }
            File(context.applicationContext.cacheDir, FOLDER).takeIf(File::exists)?.deleteRecursively()
        }
    }
}

/**
 * One sheet's reading from the [store]. A few pictures load at once, a cell that scrolls on cancels its own, and the
 * rows about to come on screen are read before they do.
 */
internal class MediaThumbnails(private val scope: CoroutineScope, private val store: MediaThumbnailStore) {
    private val loads = Dispatchers.IO.limitedParallelism(PARALLEL)
    /** Apart from the visible cells' own, so reading ahead never holds one of them up. */
    private val ahead = Dispatchers.IO.limitedParallelism(AHEAD)
    private var reading: Job? = null
    private var preparing: Job? = null

    /**
     * Gives [item]'s picture to [show], from memory at once or when it is read; until then its glance, when there is
     * one. The job to cancel, or null.
     */
    fun load(item: MediaItem, show: (Bitmap) -> Unit): Job? {
        store.picture(item)?.let {
            show(it)
            return null
        }
        store.glance(item)?.let(show)
        return scope.launch { withContext(loads) { blocking { store.read(item, it) } }?.let(show) }
    }

    /** Reads [items] ahead of the finger; a later call drops what an earlier one had not got to. */
    fun prefetch(items: List<MediaItem>) {
        reading?.cancel()
        val missing = items.filter { store.picture(it) == null }
        if (missing.isEmpty()) return
        reading = scope.launch {
            for (item in missing) launch(ahead) { blocking { store.read(item, it) } }
        }
    }

    /** With the grid at rest, has a glance of each of [items] ready, so that a fling through them shows no empty cell. */
    fun prepare(items: List<MediaItem>) {
        preparing?.cancel()
        preparing = scope.launch(ahead) {
            for (item in items) {
                if (!isActive) return@launch
                blocking { store.prepare(item, it) }
            }
        }
    }

    /** The grid moves again: the visible cells come first. */
    fun rest() {
        preparing?.cancel()
        preparing = null
    }

    /** A read off the main thread that is stopped when the caller is. */
    private suspend fun <T> blocking(read: (CancellationSignal) -> T): T {
        kotlin.coroutines.coroutineContext.ensureActive()
        val signal = CancellationSignal()
        return suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { signal.cancel() }
            waiting.resume(read(signal))
        }
    }

    private companion object {
        const val PARALLEL = 4
        const val AHEAD = 2
    }
}
