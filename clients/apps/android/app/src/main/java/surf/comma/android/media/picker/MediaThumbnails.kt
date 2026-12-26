package surf.comma.android.media.picker

import android.content.ContentResolver
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * The grid's small pictures, as MediaStore makes and keeps them: nothing is decoded at full size. A few load at once,
 * a cell that scrolls on cancels its own, and the rows about to come on screen are read before they do.
 */
internal class MediaThumbnails(
    private val scope: CoroutineScope,
    /** Reads one thumbnail; blocks. */
    private val read: (MediaItem, CancellationSignal) -> Bitmap?,
) {
    constructor(resolver: ContentResolver, scope: CoroutineScope, sizePx: Int) : this(scope, { item, signal ->
        resolver.loadThumbnail(item.uri, Size(sizePx, sizePx), signal)
    })

    private val cache = object : LruCache<Long, Bitmap>(cacheKilobytes()) {
        override fun sizeOf(key: Long, value: Bitmap) = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val loads = Dispatchers.IO.limitedParallelism(PARALLEL)
    /** Apart from the visible cells' own, so reading ahead never holds one of them up. */
    private val ahead = Dispatchers.IO.limitedParallelism(AHEAD)
    private var reading: Job? = null

    /** Gives [item]'s thumbnail to [show], from the cache at once or when it is read; the job to cancel, or null. */
    fun load(item: MediaItem, show: (Bitmap) -> Unit): Job? {
        cache[item.id]?.let {
            show(it)
            return null
        }
        return scope.launch {
            val bitmap = withContext(loads) { fetch(item) } ?: return@launch
            cache.put(item.id, bitmap)
            show(bitmap)
        }
    }

    /** Reads [items] ahead of the finger; a later call drops what an earlier one had not got to. */
    fun prefetch(items: List<MediaItem>) {
        reading?.cancel()
        val missing = items.filter { cache[it.id] == null }
        if (missing.isEmpty()) return
        reading = scope.launch {
            for (item in missing) launch {
                val bitmap = withContext(ahead) { fetch(item) } ?: return@launch
                cache.put(item.id, bitmap)
            }
        }
    }

    /** Read off the main thread, and stopped when the caller is. */
    private suspend fun fetch(item: MediaItem): Bitmap? {
        kotlin.coroutines.coroutineContext.ensureActive()
        val signal = CancellationSignal()
        return suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { signal.cancel() }
            val bitmap = runCatching { read(item, signal) }.getOrNull()
            // Its upload to the GPU starts now, not in the frame that first draws it.
            bitmap?.prepareToDraw()
            waiting.resume(bitmap)
        }
    }

    private companion object {
        const val PARALLEL = 4
        const val AHEAD = 2
        const val MAX_CACHE_KB = 64 * 1024

        /** About a hundred thumbnails: a few screens each way, and never more than an eighth of the heap's size. */
        fun cacheKilobytes() = (Runtime.getRuntime().maxMemory() / 8 / 1024).toInt().coerceAtMost(MAX_CACHE_KB)
    }
}
