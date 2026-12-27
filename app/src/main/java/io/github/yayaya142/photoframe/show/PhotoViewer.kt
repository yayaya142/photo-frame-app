package io.github.yayaya142.photoframe.show

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One photo, whole and large. It grows out of its place in the slideshow and returns there. Two
 * fingers or a double tap look closer; a tap or a swipe up or down closes it, and a swipe sideways goes on with the slideshow.
 */
@SuppressLint("ViewConstructor")
class PhotoViewer(context: Context, private val onClosed: () -> Unit, private val onTouched: () -> Unit, private val onSwipe: (forward: Boolean) -> Unit) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val matrix = Matrix()
    private val path = Path()
    private val from = RectF()
    private val whole = RectF()
    private val now = RectF()
    private var bitmap: Bitmap? = null
    private var motion: ValueAnimator? = null
    /** 0 in its place in the slideshow, 1 large. */
    private var grown = 0f
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var closing = false

    val isOpen get() = visibility == VISIBLE && !closing
    var colors: android.graphics.ColorFilter?
        get() = paint.colorFilter
        set(v) { paint.colorFilter = v }

    init { visibility = GONE }

    /** Takes over [photo] and recycles it in the end. */
    fun open(photo: Bitmap, place: RectF) {
        motion?.cancel()
        bitmap?.recycle()
        bitmap = photo
        from.set(place)
        closing = false; grown = 0f; zoom = 1f; panX = 0f; panY = 0f
        visibility = VISIBLE
        animateTo(1f, 340) {}
    }

    fun close(slowly: Boolean = true) {
        if (visibility != VISIBLE || closing && slowly) return
        closing = true
        motion?.cancel()
        if (slowly) animateTo(0f, 240, ::gone) else gone()
    }

    private fun gone() {
        if (visibility != VISIBLE) return
        visibility = GONE
        closing = false
        bitmap?.recycle()
        bitmap = null
        onClosed()
    }

    private fun animateTo(target: Float, ms: Long, end: () -> Unit) {
        val z = zoom; val x = panX; val y = panY
        val start = grown
        motion = ValueAnimator.ofFloat(0f, 1f).setDuration(ms).apply {
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                val t = it.animatedValue as Float
                grown = start + (target - start) * t
                if (target == 0f) { zoom = z + (1 - z) * t; panX = x * (1 - t); panY = y * (1 - t) }
                invalidate()
                if (t >= 1f) end()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val b = bitmap?.takeIf { !it.isRecycled } ?: return
        canvas.drawColor(Color.argb((224 * grown).toInt().coerceIn(0, 255), 0, 0, 0))
        // At first it covers its place like the slideshow does, in the end it is seen whole.
        val fill = max(from.width() / b.width, from.height() / b.height)
        val fit = fitted(b)
        val scale = (fill + (fit - fill) * grown) * zoom
        val cx = from.centerX() + (width / 2f - from.centerX()) * grown + panX
        val cy = from.centerY() + (height / 2f - from.centerY()) * grown + panY
        whole.set(cx - b.width * scale / 2, cy - b.height * scale / 2, cx + b.width * scale / 2, cy + b.height * scale / 2)
        now.set(
            max(whole.left, from.left + (whole.left - from.left) * grown), max(whole.top, from.top + (whole.top - from.top) * grown),
            min(whole.right, from.right + (whole.right - from.right) * grown), min(whole.bottom, from.bottom + (whole.bottom - from.bottom) * grown),
        )
        val corner = 14 * density * grown
        if (grown > .02f && zoom <= 1.01f) {
            shade.color = Color.argb((26 * grown).toInt(), 0, 0, 0)
            for (i in 1..4) canvas.drawRoundRect(now.left - i * 5 * density, now.top - i * 2 * density, now.right + i * 5 * density, now.bottom + i * 6 * density, corner + i * 5 * density, corner + i * 5 * density, shade)
        }
        path.reset(); path.addRoundRect(now, corner, corner, Path.Direction.CW)
        canvas.save(); canvas.clipPath(path)
        matrix.setScale(scale, scale); matrix.postTranslate(whole.left, whole.top)
        canvas.drawBitmap(b, matrix, paint)
        canvas.restore()
    }

    private fun fitted(b: Bitmap) = min(width * .94f / b.width, height * .94f / b.height)

    private fun zoomTo(value: Float, x: Float, y: Float) {
        val next = value.coerceIn(1f, 5f)
        val by = next / zoom
        // The spot under the fingers stays where it is.
        panX = (panX + width / 2f - x) * by + x - width / 2f
        panY = (panY + height / 2f - y) * by + y - height / 2f
        zoom = next
        hold()
    }

    private fun hold() {
        val b = bitmap ?: return
        val scale = fitted(b) * zoom
        val roomX = max(0f, (b.width * scale - width) / 2)
        val roomY = max(0f, (b.height * scale - height) / 2)
        panX = panX.coerceIn(-roomX, roomX)
        panY = panY.coerceIn(-roomY, roomY)
        invalidate()
    }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomTo(zoom * d.scaleFactor, d.focusX, d.focusY); return true }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { performClick(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoomTo(if (zoom > 1.3f) 1f else 2.5f, e.x, e.y); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1f || pinch.isInProgress) return false
            panX -= dx; panY -= dy; hold()
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (zoom > 1f) return false
            if (abs(vy) > abs(vx)) close() else onSwipe(vx < 0)
            return true
        }
    })

    override fun performClick(): Boolean { super.performClick(); close(); return true }

    @SuppressLint("ClickableViewAccessibility") // The gestures call performClick.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE) return false
        onTouched()
        if (closing || grown < 1f) return true
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }
}
