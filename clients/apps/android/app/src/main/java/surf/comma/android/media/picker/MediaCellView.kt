package surf.comma.android.media.picker

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.Job
import surf.comma.android.R
import surf.comma.android.ui.composer.ComposerStyle
import surf.comma.android.ui.theme.DesignTypography
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A square of the grid: a photo or video with its place in the selection, or the camera tile. */
internal class MediaCellView(context: Context, private val style: ComposerStyle) : FrameLayout(context) {
    private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val duration = TextView(context)
    private val badge = TextView(context)
    private val veil = View(context)
    private var load: Job? = null

    init {
        setBackgroundColor(style.bgQuaternary)
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        veil.setBackgroundColor(VEIL)
        addView(veil, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        duration.apply {
            style.applyText(this, DesignTypography.Level.SMALL)
            setTextColor(style.onBrand)
            setShadowLayer(style.dp(3f), 0f, style.dp(1f), SHADOW)
        }
        addView(duration, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(style.dp(6), 0, 0, style.dp(5))
        })
        badge.apply {
            style.applyText(this, DesignTypography.Level.SMALL)
            setTextColor(style.onBrand)
            gravity = Gravity.CENTER
        }
        addView(badge, LayoutParams(style.dp(BADGE_DP), style.dp(BADGE_DP), Gravity.TOP or Gravity.END).apply {
            setMargins(0, style.dp(6), style.dp(6), 0)
        })
        listOf(picture, veil, duration, badge).forEach { it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        isClickable = true
        isFocusable = true
    }

    /** Always square, as wide as its column. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)

    fun camera() {
        load?.cancel()
        picture.scaleType = ImageView.ScaleType.CENTER
        picture.setImageResource(R.drawable.ic_composer_camera)
        picture.setColorFilter(style.fgPrimary)
        veil.visibility = GONE
        duration.visibility = GONE
        badge.visibility = GONE
        isSelected = false
        stateDescription = null
        contentDescription = context.getString(R.string.composer_attach_camera)
    }

    fun bind(item: MediaItem, order: Int, thumbnails: MediaThumbnails) {
        load?.cancel()
        picture.scaleType = ImageView.ScaleType.CENTER_CROP
        picture.clearColorFilter()
        load = thumbnails.show(item, picture)
        duration.visibility = if (item.video) VISIBLE else GONE
        duration.text = if (item.video) length(item.durationMillis) else null
        val date = DATE.format(Instant.ofEpochMilli(item.takenAt).atZone(ZoneId.systemDefault()))
        contentDescription = context.getString(if (item.video) R.string.media_picker_video else R.string.media_picker_photo, date)
        selected(order)
    }

    fun selected(order: Int) {
        val picked = order > 0
        isSelected = picked
        veil.visibility = if (picked) VISIBLE else GONE
        badge.visibility = VISIBLE
        badge.text = if (picked) order.toString() else null
        badge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (picked) style.brand else EMPTY_BADGE)
            setStroke(style.dp(2), style.onBrand)
        }
        stateDescription = if (picked) context.getString(R.string.media_picker_picked, order) else null
    }

    fun recycle() {
        load?.cancel()
        load = null
        picture.setImageDrawable(null)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (badge.visibility == VISIBLE) {
            info.isCheckable = true
            info.isChecked = isSelected
        }
    }

    internal companion object {
        private const val BADGE_DP = 24
        private const val VEIL = 0x40000000
        private const val SHADOW = 0x99000000.toInt()
        private const val EMPTY_BADGE = 0x33000000
        private val DATE = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

        fun length(millis: Long): String {
            val seconds = (millis + 500) / 1000
            val minutes = seconds / 60
            return if (minutes >= 60) "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds % 60)
            else "%d:%02d".format(minutes, seconds % 60)
        }
    }
}
