package surf.comma.android.performance

import android.app.Activity
import android.app.Application
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Display
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import surf.comma.android.AppVersion
import java.util.Locale

/** One line of the recording: a scene, still or scrolling. */
data class FrameLine(val scene: FrameScene, val scrolling: Boolean, val frames: FrameSummary)

/** Everything measured since the recording started. */
class FrameReport(
    val lines: List<FrameLine>,
    /** From the process starting to its first frame on screen; null when the recording began later. */
    val coldStartMs: Long?,
    val refreshRate: Float,
    val heapMb: Int,
    val nativeHeapMb: Int,
)

/**
 * Measures the app's own frames on the phone it runs on, for as long as the person keeps it on in Settings. The system
 * hands over each frame's times ([Window.addOnFrameMetricsAvailableListener]) on a thread of the recorder's own, so
 * measuring costs the screen nothing. Only times and the scene's name are kept, in memory; nothing leaves the phone
 * unless the person shares the report.
 */
internal object FrameRecorder : Application.ActivityLifecycleCallbacks {
    private const val PREFS = "frame_recorder"
    private const val KEY_ON = "on"
    /** A frame this long after the last scroll step still belongs to the scroll. */
    private const val SCROLL_TAIL_NANOS = 60_000_000L

    private class Watch(val frames: Window.OnFrameMetricsAvailableListener, val scroll: ViewTreeObserver.OnScrollChangedListener)

    private val watches = HashMap<Activity, Watch>()
    private var app: Application? = null
    private var thread: HandlerThread? = null
    @Volatile private var scrolledAt = 0L
    @Volatile private var coldStart: Long? = null
    @Volatile private var refreshRate = 0f
    private var firstWindow = true
    private val tallies = HashMap<Pair<FrameScene, Boolean>, FrameTally>()

    @Volatile var on = false
        private set

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Goes on with a recording the person left on, from the process's first window. */
    fun install(app: Application) {
        this.app = app
        if (prefs(app).getBoolean(KEY_ON, false)) begin()
    }

    fun set(enabled: Boolean, current: Activity) {
        prefs(current).edit().putBoolean(KEY_ON, enabled).apply()
        if (enabled == on) return
        if (enabled) {
            clear()
            firstWindow = false
            app = current.application
            begin()
            watch(current)
        } else end()
    }

    fun clear() = synchronized(tallies) { tallies.clear() }

    private fun begin() {
        on = true
        thread = HandlerThread("frame-recorder", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        app?.registerActivityLifecycleCallbacks(this)
    }

    private fun end() {
        on = false
        app?.unregisterActivityLifecycleCallbacks(this)
        watches.keys.toList().forEach(::unwatch)
        thread?.quitSafely()
        thread = null
    }

    private fun watch(activity: Activity) {
        val worker = thread ?: return
        if (watches.containsKey(activity)) return
        val cold = firstWindow
        firstWindow = false
        val watch = Watch(
            frames = { _, metrics, _ -> record(metrics, cold) },
            scroll = { scrolledAt = System.nanoTime() },
        )
        watches[activity] = watch
        refreshRate = activity.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        // A window drawn without the GPU has no frame times to give.
        runCatching { activity.window.addOnFrameMetricsAvailableListener(watch.frames, Handler(worker.looper)) }
        activity.window.decorView.viewTreeObserver.addOnScrollChangedListener(watch.scroll)
    }

    private fun unwatch(activity: Activity) {
        val watch = watches.remove(activity) ?: return
        // The window has none left once it lost its renderer.
        runCatching { activity.window.removeOnFrameMetricsAvailableListener(watch.frames) }
        activity.window.decorView.viewTreeObserver.takeIf { it.isAlive }?.removeOnScrollChangedListener(watch.scroll)
    }

    private fun record(metrics: FrameMetrics, cold: Boolean) {
        val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val began = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) {
            if (cold && coldStart == null) {
                coldStart = (began + total) / 1_000_000 - Process.getStartUptimeMillis()
            }
            // A window's first frame is a launch, not a frame of a motion.
            return
        }
        add(FrameScene.current, began - scrolledAt < SCROLL_TAIL_NANOS && scrolledAt != 0L, total,
            metrics.getMetric(FrameMetrics.DEADLINE),
            main = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + metrics.getMetric(FrameMetrics.ANIMATION_DURATION) +
                metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + metrics.getMetric(FrameMetrics.DRAW_DURATION),
            render = metrics.getMetric(FrameMetrics.SYNC_DURATION) + metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
                metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION),
            gpu = metrics.getMetric(FrameMetrics.GPU_DURATION))
    }

    internal fun add(scene: FrameScene, scrolling: Boolean, total: Long, allowed: Long, main: Long, render: Long, gpu: Long) =
        synchronized(tallies) { tallies.getOrPut(scene to scrolling) { FrameTally() }.add(total, allowed, main, render, gpu) }

    /** What was measured so far, the scenes in their own order. */
    fun report(): FrameReport {
        val lines = synchronized(tallies) {
            tallies.map { (key, tally) -> FrameLine(key.first, key.second, tally.summary()) }
        }.sortedWith(compareBy({ it.scene }, { it.scrolling }))
        val runtime = Runtime.getRuntime()
        return FrameReport(lines, coldStart, refreshRate, ((runtime.totalMemory() - runtime.freeMemory()) shr 20).toInt(),
            (Debug.getNativeHeapAllocatedSize() shr 20).toInt())
    }

    /** The report as a table to paste anywhere: the phone's model, the version and the times, nothing of the person's. */
    fun text(context: Context, report: FrameReport = report()): String = buildString {
        val version = AppVersion.of(context)
        appendLine("Comma ${version.name} (${version.code}) · ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · " +
            "%.0f Hz".format(Locale.ROOT, report.refreshRate))
        report.coldStartMs?.let { appendLine("Cold start to first frame: $it ms") }
        appendLine("Heap: ${report.heapMb} MB · native ${report.nativeHeapMb} MB")
        appendLine()
        appendLine("| Flow | Frames | Late % | p50 | p90 | p95 | p99 | Worst | Frozen | Main | Render | GPU |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|")
        for (line in report.lines) with(line.frames) {
            val name = line.scene.name.lowercase(Locale.ROOT).replace('_', ' ') + if (line.scrolling) " scroll" else ""
            appendLine("| $name | $frames | " + listOf(latePercent, p50, p90, p95, p99, worst)
                .joinToString(" | ") { "%.1f".format(Locale.ROOT, it) } + " | $frozen | " +
                listOf(main, render, gpu).joinToString(" | ") { "%.1f".format(Locale.ROOT, it) } + " |")
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    // Once the activity has its content: asking for the window's view earlier would make one for it.
    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) = watch(activity)
    override fun onActivityStarted(activity: Activity) = watch(activity)
    override fun onActivityStopped(activity: Activity) = unwatch(activity)
    override fun onActivityDestroyed(activity: Activity) = unwatch(activity)
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
