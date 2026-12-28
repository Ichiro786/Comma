package surf.comma.android.media.picker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.dynamicanimation.animation.FloatPropertyCompat
import kotlinx.coroutines.Job
import surf.comma.android.R
import surf.comma.android.ui.composer.ComposerStyle
import surf.comma.android.ui.theme.DesignFonts
import surf.comma.android.ui.theme.DesignSpring
import surf.comma.android.ui.theme.SurfaceSpec
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.min

/** What every cell of one grid paints with, made once for all of them. */
internal class MediaCellPaints(context: Context, style: ComposerStyle) {
    val ground = style.bgQuaternary
    val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    val veil = Paint().apply { color = VEIL }
    val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.brand }
    val hollow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = EMPTY_BADGE }
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = style.dp(2f)
        color = style.onBrand
    }
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.onBrand
        textSize = style.dp(TEXT_DP) * context.resources.configuration.fontScale.coerceAtMost(MAX_FONT_SCALE)
        typeface = runCatching { DesignFonts.inter(context, DesignFonts.medium) }.getOrDefault(Typeface.DEFAULT)
        setShadowLayer(style.dp(3f), 0f, style.dp(1f), SHADOW)
    }
    val number = Paint(text).apply {
        textAlign = Paint.Align.CENTER
        clearShadowLayer()
    }
    val camera: Drawable? = context.getDrawable(R.drawable.ic_composer_camera)?.mutate()?.apply { setTint(style.fgPrimary) }
    val badgeRadius = style.dp(11f)
    val inset = style.dp(6f)
    val cameraSize = style.dp(24)

    private companion object {
        const val VEIL = 0x40000000
        const val SHADOW = 0x99000000.toInt()
        const val EMPTY_BADGE = 0x33000000
        const val TEXT_DP = 12f
        const val MAX_FONT_SCALE = 1.4f
    }
}

/**
 * A square of the grid: a photo or video with its place in the selection, or the camera tile. It draws itself, so a
 * thumbnail that arrives while the grid flies past repaints one square and lays nothing out.
 */
internal class MediaCellView(context: Context, private val paints: MediaCellPaints) : View(context) {
    var item: MediaItem? = null
        private set
    private var camera = false
    private var order = 0
    private var picture: Bitmap? = null
    private var orderText = ""
    private var lengthText = ""
    private var load: Job? = null
    private var picked = 0f
    private var pop: DesignSpring<MediaCellView>? = null
    private val from = Rect()
    private val to = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    /** Always square, as wide as its column. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(side, side)
    }

    fun camera() {
        clear()
        camera = true
        invalidate()
    }

    fun bind(value: MediaItem, order: Int, thumbnails: MediaThumbnails) {
        if (item?.key == value.key && !camera && (picture != null || load?.isActive == true)) return selected(order)
        clear()
        item = value
        lengthText = if (value.video) length(value.durationMillis) else ""
        load = thumbnails.load(value) {
            picture = it
            invalidate()
        }
        selected(order)
        invalidate()
    }

    /** [moving] for a pick made just now: the badge pops and the picture gives way. Cells that fly past only change. */
    fun selected(value: Int, moving: Boolean = false) {
        if (order == value) return
        val was = order > 0
        order = value
        if (was != (value > 0)) {
            if (moving && isAttachedToWindow) (pop ?: DesignSpring(this, PICKED, SurfaceSpec.openAlong, 0.004f).also { pop = it }).animateTo(if (value > 0) 1f else 0f)
            else { pop?.cancel(); picked = if (value > 0) 1f else 0f }
        }
        orderText = if (value > 0) value.toString() else ""
        isSelected = value > 0
        invalidate()
    }

    fun clear() {
        load?.cancel()
        load = null
        picture = null
        item = null
        camera = false
        lengthText = ""
        selected(0)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(paints.ground)
        if (camera) {
            val left = (width - paints.cameraSize) / 2
            val top = (height - paints.cameraSize) / 2
            paints.camera?.setBounds(left, top, left + paints.cameraSize, top + paints.cameraSize)
            paints.camera?.draw(canvas)
            return
        }
        // A place whose picture is still to come is plain: a ring on nothing reads as a fault.
        if (item == null || picture == null && order == 0) return
        picture?.let {
            // The middle square of the picture fills the cell.
            val side = min(it.width, it.height)
            from.set((it.width - side) / 2, (it.height - side) / 2, (it.width + side) / 2, (it.height + side) / 2)
            val give = width * GIVE * picked
            to.set(give, give, width - give, height - give)
            canvas.drawBitmap(it, from, to, paints.picture)
        }
        if (picked > 0f) canvas.drawRect(to, paints.veil)
        if (lengthText.isNotEmpty()) canvas.drawText(lengthText, paints.inset, height - paints.inset - paints.text.descent(), paints.text)
        val x = width - paints.inset - paints.badgeRadius
        val y = paints.inset + paints.badgeRadius
        canvas.drawCircle(x, y, paints.badgeRadius, paints.hollow)
        // Past 1 the spring carries the badge a little over its size, and back.
        if (picked > 0f) canvas.drawCircle(x, y, paints.badgeRadius * picked, paints.badge)
        canvas.drawCircle(x, y, paints.badgeRadius, paints.ring)
        if (order > 0) canvas.drawText(orderText, x, y - (paints.number.ascent() + paints.number.descent()) / 2f, paints.number)
    }

    /** Said only when something listens: a localized date for every cell of a fling is work no one hears. */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val shown = item
        if (camera) {
            info.contentDescription = context.getString(R.string.composer_attach_camera)
        } else if (shown != null) {
            val date = DATE.format(Instant.ofEpochMilli(shown.takenAt).atZone(ZoneId.systemDefault()))
            info.contentDescription = context.getString(if (shown.video) R.string.media_picker_video else R.string.media_picker_photo, date)
            info.isCheckable = true
            info.isChecked = order > 0
            if (order > 0) info.stateDescription = context.getString(R.string.media_picker_picked, order)
        }
    }

    internal companion object {
        /** How much of its side a picked picture gives way on each edge. */
        private const val GIVE = 0.05f
        private val PICKED = object : FloatPropertyCompat<MediaCellView>("cellPicked") {
            override fun getValue(cell: MediaCellView) = cell.picked
            override fun setValue(cell: MediaCellView, value: Float) { cell.picked = value; cell.invalidate() }
        }
        private val DATE = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

        fun length(millis: Long): String {
            val seconds = (millis + 500) / 1000
            val minutes = seconds / 60
            return if (minutes >= 60) "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds % 60)
            else "%d:%02d".format(minutes, seconds % 60)
        }
    }
}
