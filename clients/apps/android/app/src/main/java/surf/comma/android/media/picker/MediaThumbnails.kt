package surf.comma.android.media.picker

import android.content.ContentResolver
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The grid's small pictures, as MediaStore makes and keeps them: nothing is decoded at full size. A few load at once,
 * and a cell that scrolls on cancels its own.
 */
internal class MediaThumbnails(
    private val resolver: ContentResolver,
    private val scope: CoroutineScope,
    private val sizePx: Int,
) {
    private val cache = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount / 1024
    }
    private val loads = Dispatchers.IO.limitedParallelism(PARALLEL)

    /**
     * Puts [item]'s thumbnail in [view], from the cache at once or when it is read. A reused view's earlier load is
     * cancelled, so it cannot land on the new item; the load is kept in the view's tag.
     */
    fun show(item: MediaItem, view: ImageView): Job? {
        (view.tag as? Job)?.cancel()
        view.tag = null
        val cached = cache[item.id]
        view.setImageBitmap(cached)
        if (cached != null) return null
        return scope.launch {
            val signal = CancellationSignal()
            val bitmap = try {
                withContext(loads) {
                    ensureActive()
                    runCatching { resolver.loadThumbnail(item.uri, Size(sizePx, sizePx), signal) }.getOrNull()
                }
            } finally {
                signal.cancel()
            } ?: return@launch
            cache.put(item.id, bitmap)
            view.setImageBitmap(bitmap)
        }.also { view.tag = it }
    }

    private companion object {
        const val PARALLEL = 4
    }
}
