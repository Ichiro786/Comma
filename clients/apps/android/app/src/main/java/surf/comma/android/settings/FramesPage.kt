package surf.comma.android.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.view.View
import surf.comma.android.R
import surf.comma.android.performance.FrameRecorder
import surf.comma.android.settings.desktop.SwitchRow
import surf.comma.android.settings.desktop.describedRow
import surf.comma.android.settings.desktop.infoRow

/** Settings › Frame times: records how long the app's frames take on this phone, and hands the table over. */
internal class FramesPage(private val ctx: SettingsContext) : SettingsPage {
    override val key = KEY
    private val activity = ctx.activity
    private val layout = SettingsPageLayout(activity, activity.getString(R.string.frames_title)) { ctx.back() }
    override val view: View = layout
    private val record = SwitchRow(activity, activity.getString(R.string.frames_record)) { on ->
        FrameRecorder.set(on, activity)
        render()
    }
    private val results = SettingsSection(activity, activity.getString(R.string.frames_results))
    private val copy = SettingsRow(activity, null, activity.getString(R.string.frames_copy)).onClick {
        activity.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.frames_title), FrameRecorder.text(activity)))
        ctx.toast(activity.getString(R.string.frames_copied), failure = false)
    }
    private val share = SettingsRow(activity, null, activity.getString(R.string.frames_share)).onClick {
        activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, FrameRecorder.text(activity)), null))
    }
    private val clear = SettingsRow(activity, null, activity.getString(R.string.frames_clear)).onClick {
        FrameRecorder.clear()
        render()
    }

    init {
        record.row.id = R.id.settings_frames_record
        copy.id = R.id.settings_frames_copy
        layout.section(SettingsSection(activity, null).add(record.row).footer(activity.getString(R.string.frames_footer)), top = 0)
        layout.section(results)
        layout.section(SettingsSection(activity, null).add(copy).add(share).add(clear))
        ctx.onRender(this, ::render)
    }

    private fun render() {
        record.set(FrameRecorder.on)
        val report = FrameRecorder.report()
        results.card.removeAllViews()
        report.coldStartMs?.let { results.add(activity.infoRow(activity.getString(R.string.frames_cold_start),
            activity.getString(R.string.frames_ms, it.toString()))) }
        for (line in report.lines) {
            val scene = activity.getString(line.scene.title)
            val frames = line.frames
            results.add(activity.describedRow(
                if (line.scrolling) activity.getString(R.string.frames_scrolling, scene) else scene,
                activity.getString(R.string.frames_line, frames.frames, frames.p50, frames.p95, frames.p99, frames.worst),
                activity.getString(R.string.frames_late, frames.latePercent),
                if (frames.latePercent > LATE_LIMIT) R.color.token_text_error_primary else R.color.token_text_tertiary))
        }
        val measured = report.lines.isNotEmpty()
        if (!measured) results.add(activity.infoRow(activity.getString(R.string.frames_none)))
        listOf(copy, share, clear).forEach { it.isEnabled = measured }
        results.footer(if (measured) activity.getString(R.string.frames_memory, report.heapMb, report.nativeHeapMb, report.refreshRate) else null)
    }

    companion object {
        const val KEY = "frames"
        /** Percent of late frames over which a line is marked. */
        private const val LATE_LIMIT = 5f
    }
}
