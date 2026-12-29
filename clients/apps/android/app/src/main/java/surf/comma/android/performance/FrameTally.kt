package surf.comma.android.performance

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** How a scene's frames went, in milliseconds. */
data class FrameSummary(
    val frames: Int,
    /** Frames that missed the time the display gave them. */
    val late: Int,
    val p50: Float,
    val p90: Float,
    val p95: Float,
    val p99: Float,
    val worst: Float,
    /** Frames over 700 ms. */
    val frozen: Int,
    /** The median time on the app's main thread, on its render thread and on the GPU. */
    val main: Float,
    val render: Float,
    val gpu: Float,
) {
    val latePercent: Float get() = if (frames == 0) 0f else late * 100f / frames
}

/** Counts frame times in steps of a quarter millisecond: a fixed size however long the recording runs. */
internal class FrameTally {
    private class Steps {
        val counts = IntArray(STEPS + 1)
        var total = 0

        fun add(nanos: Long) {
            counts[(max(0L, nanos) / STEP_NANOS).coerceAtMost(STEPS.toLong()).toInt()]++
            total++
        }

        /** The upper edge of the step the [share] of all frames lies under. */
        fun at(share: Float): Float {
            if (total == 0) return 0f
            var left = ceil(total * share).toInt().coerceAtLeast(1)
            for (step in counts.indices) {
                left -= counts[step]
                if (left <= 0) return (step + 1) * STEP_MS
            }
            return counts.size * STEP_MS
        }
    }

    private val whole = Steps()
    private val main = Steps()
    private val render = Steps()
    private val gpu = Steps()
    private var late = 0
    private var frozen = 0
    private var worst = 0L

    fun add(total: Long, allowed: Long, main: Long, render: Long, gpu: Long) {
        whole.add(total)
        this.main.add(main)
        this.render.add(render)
        this.gpu.add(gpu)
        if (total > allowed) late++
        if (total > FROZEN_NANOS) frozen++
        worst = max(worst, total)
    }

    fun summary(): FrameSummary {
        val top = worst / 1e6f
        return FrameSummary(whole.total, late, min(top, whole.at(.5f)), min(top, whole.at(.9f)), min(top, whole.at(.95f)),
            min(top, whole.at(.99f)), top, frozen, main.at(.5f), render.at(.5f), gpu.at(.5f))
    }

    private companion object {
        const val STEP_MS = .25f
        const val STEP_NANOS = 250_000L
        /** One second; what is longer is only in [worst]. */
        const val STEPS = 4_000
        const val FROZEN_NANOS = 700_000_000L
    }
}
