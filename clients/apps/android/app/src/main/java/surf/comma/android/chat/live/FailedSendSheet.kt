package surf.comma.android.chat.live

import android.app.Activity
import android.view.Gravity
import android.widget.LinearLayout
import surf.comma.android.R
import surf.comma.android.settings.SettingsDialog
import surf.comma.android.settings.dp
import surf.comma.android.settings.text
import surf.comma.android.ui.kit.dpf
import surf.comma.android.ui.kit.pressedFill
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignTypography.Level
import surf.comma.android.ui.theme.SurfaceSpec

enum class FailedSendChoice { RETRY, DELETE }

/**
 * What to do with an unsent message, by its list row. Retry sends it again with its original
 * client request id; delete removes only the local pending copy, since nothing reached the server.
 */
class FailedSendActions(
    private val requestIdFor: (rowId: Long) -> String?,
    private val retry: (clientRequestId: String) -> Unit,
    private val delete: (clientRequestId: String) -> Unit,
) {
    /** Whether [rowId] is an unsent message that has options. */
    fun has(rowId: Long) = requestIdFor(rowId) != null

    fun choose(rowId: Long, choice: FailedSendChoice) {
        val requestId = requestIdFor(rowId) ?: return
        when (choice) {
            FailedSendChoice.RETRY -> retry(requestId)
            FailedSendChoice.DELETE -> delete(requestId)
        }
    }
}

/** The two choices for an unsent message, on a card at the foot of the screen. */
internal class FailedSendSheet(activity: Activity, private val onChoice: (FailedSendChoice) -> Unit) : SettingsDialog(activity, atFoot = true) {
    init {
        card.setPadding(activity.dp(8), 0, activity.dp(8), activity.dp(8))
        grabber()
        fun row(id: Int, label: Int, color: Int, choice: FailedSendChoice) = activity.text(Level.REGULAR, color, DesignFonts.medium).apply {
            this.id = id
            setText(label)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = activity.dp(52)
            setPadding(activity.dp(16), 0, activity.dp(16), 0)
            isClickable = true
            isFocusable = true
            pressedFill(R.color.token_surface_ink, activity.dpf(SurfaceSpec.DIALOG_RADIUS_DP - 8f))
            setOnClickListener {
                dismiss()
                onChoice(choice)
            }
        }
        card.addView(row(R.id.failed_send_retry, R.string.chat_retry, R.color.token_text_primary, FailedSendChoice.RETRY), LinearLayout.LayoutParams(-1, -2))
        card.addView(row(R.id.failed_send_delete, R.string.chat_delete, R.color.token_text_error_primary, FailedSendChoice.DELETE), LinearLayout.LayoutParams(-1, -2))
    }
}
