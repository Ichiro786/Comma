package surf.comma.android.media.picker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout
import surf.comma.android.media.viewer.ZoomImageView
import surf.comma.android.media.viewer.ZoomState

/** One picture of the grid held up to look at: two fingers or a double tap bring it closer, a tap puts it back. */
@SuppressLint("ViewConstructor")
internal class MediaPeek(context: Context, private val close: () -> Unit) : FrameLayout(context) {
    private val picture = ZoomImageView(context)
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val geometry = picture.geometry ?: return false
            picture.jumpTo(geometry.zoomBy(picture.state, detector.scaleFactor, detector.focusX, detector.focusY))
            return true
        }
    })
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = performClick()
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val geometry = picture.geometry ?: return false
            picture.animateTo(geometry.doubleTapTarget(picture.state, e.x, e.y))
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val geometry = picture.geometry ?: return false
            if (pinch.isInProgress || !picture.state.zoomed) return false
            picture.jumpTo(geometry.panBy(picture.state, -distanceX, -distanceY).first)
            return true
        }
    })

    init {
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnClickListener { close() }
    }

    fun show(bitmap: Bitmap?) {
        if (bitmap != null) picture.setDrawable(BitmapDrawable(resources, bitmap))
    }

    fun clear() = picture.reset()

    @SuppressLint("ClickableViewAccessibility") // A single tap is performClick, above.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        taps.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            picture.geometry?.let { geometry ->
                val rest = if (picture.state.scale < 1f) ZoomState() else geometry.clamp(picture.state)
                if (rest != picture.state) picture.animateTo(rest)
            }
        }
        return true
    }
}
