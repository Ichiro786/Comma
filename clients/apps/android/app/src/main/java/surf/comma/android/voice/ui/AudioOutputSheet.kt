package surf.comma.android.voice.ui

import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import surf.comma.android.R
import surf.comma.android.settings.SettingsDialog
import surf.comma.android.settings.dp
import surf.comma.android.ui.kit.dpf
import surf.comma.android.ui.kit.pressedFill
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignTypography
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceSpec
import surf.comma.android.voice.CallAudioOutput
import surf.comma.android.voice.CallController
import surf.comma.android.voice.CallControllerState

/**
 * "Change audio output": a sheet from the bottom with the four outputs, the current one marked
 * Selected and the ones not connected greyed out. It follows the call while open, so plugging in
 * headphones lights their row; picking one switches the call and closes the sheet.
 */
internal class AudioOutputSheet(
    private val activity: ComponentActivity,
    private val controller: CallController,
    private val onClosed: () -> Unit,
) : SettingsDialog(activity, atFoot = true) {
    private val rows = CallAudioOutput.entries.associateWith { Row(it) }
    private val watching: Job

    init {
        card.id = R.id.call_output_sheet
        card.setPadding(activity.dp(8), 0, activity.dp(8), activity.dp(8))
        grabber()
        card.addView(title(activity.getText(R.string.call_output_title)), LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = activity.dp(SIDE_DP)
            marginEnd = activity.dp(SIDE_DP)
            topMargin = activity.dp(4)
            bottomMargin = activity.dp(8)
        })
        rows.values.forEach { card.addView(it, LinearLayout.LayoutParams(-1, activity.dp(ROW_DP))) }
        watching = activity.lifecycleScope.launch { controller.state.collect(::render) }
    }

    override fun onClosing() {
        watching.cancel()
        onClosed()
    }

    private fun render(state: CallControllerState) {
        if (!state.busy) {
            dismiss()
            return
        }
        val selected = state.selected
        rows.forEach { (output, row) -> row.bind(available = output in state.outputs, selected = output == selected) }
    }

    private inner class Row(private val output: CallAudioOutput) : LinearLayout(activity) {
        private val mark = TextView(activity).apply {
            DesignTypography.applyTo(this, Level.SMALL)
            setTextColor(activity.getColor(R.color.token_text_tertiary))
            setText(R.string.call_output_selected)
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(SIDE_DP), 0, activity.dp(SIDE_DP), 0)
            addView(ImageView(activity).apply {
                setImageResource(CallPresentation.outputIcon(output))
                setColorFilter(activity.getColor(R.color.token_fg_primary))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(activity.dp(24), activity.dp(24)))
            addView(TextView(activity).apply {
                DesignTypography.applyTo(this, Level.REGULAR, DesignFonts.medium)
                setTextColor(activity.getColor(R.color.token_text_primary))
                setText(CallPresentation.outputLabel(output))
            }, LayoutParams(0, -2, 1f).apply { marginStart = activity.dp(14) })
            addView(mark, LayoutParams(-2, -2))
            isClickable = true
            isFocusable = true
            pressedFill(R.color.token_surface_ink, activity.dpf(SurfaceSpec.DIALOG_RADIUS_DP - 8f))
            setOnClickListener {
                controller.select(output)
                postDelayed({ dismiss() }, PICKED_MS)
            }
        }

        fun bind(available: Boolean, selected: Boolean) {
            isEnabled = available
            alpha = if (available) 1f else DISABLED_ALPHA
            mark.visibility = if (selected) VISIBLE else GONE
            isSelected = selected
        }
    }

    private companion object {
        const val DISABLED_ALPHA = 0.35f
        const val ROW_DP = 56
        const val SIDE_DP = 16
        /** Long enough to see the pick land before the sheet goes. */
        const val PICKED_MS = 120L
    }
}
