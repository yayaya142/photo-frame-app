package io.github.yayaya142.photoframe.show

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Transition
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** What is on the screen at one time: one photo, or two that share it. */
class Slide(val frames: List<Frame>) {
    val photos: List<Photo> get() = frames.map { it.photo }
    internal val moves = frames.map { Move() }
    internal var startedAt = 0L

    fun recycle() = frames.forEach { it.recycle() }

    /** A slow zoom with a slight drift, different for every photo. */
    internal class Move {
        val zoomIn = Random.nextBoolean()
        val driftX = Random.nextFloat() * 2 - 1
        val driftY = Random.nextFloat() * 2 - 1
    }
}

/** Draws slides with transitions and motion. Idle (no redraws) whenever nothing moves. */
class SlideView(context: Context) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val box = RectF()
    private var current: Slide? = null
    private var previous: Slide? = null
    private var transition = Transition.NONE
    private var direction = 1
    private var transitionStart = 0L
    private var transitionMs = 0L
    private var pausedAt = 0L

    /** False where several views share the same photos, as the previews do. */
    var ownsFrames = true
    var motion = true
    /** How long the motion of one slide lasts. */
    var slideMs = 15_000L
    var clock: () -> Long = SystemClock::uptimeMillis

    val slide: Slide? get() = current
    val isTransitioning get() = previous != null

    init { setBackgroundColor(Color.BLACK) }

    /** @param direction 1 when the new slide comes from the right, -1 from the left. */
    fun show(slide: Slide, transition: Transition, durationMs: Long, direction: Int = 1) {
        previous?.drop()
        previous = current
        current = slide.also { it.startedAt = now() }
        this.transition = transition
        this.direction = direction
        transitionMs = durationMs
        transitionStart = clock()
        if (transition == Transition.NONE || durationMs <= 0) dropPrevious()
        contentDescription = null
        invalidate()
    }

    fun clear() {
        dropPrevious()
        current?.drop()
        current = null
        invalidate()
    }

    /** Stops the motion where it is. */
    var paused = false
        set(value) {
            if (field == value) return
            if (value) pausedAt = clock() else current?.let { it.startedAt += clock() - pausedAt }
            field = value
            invalidate()
        }

    private fun now() = if (paused) pausedAt else clock()

    private fun Slide.drop() { if (ownsFrames) recycle() }
    private fun dropPrevious() { previous?.drop(); previous = null }

    override fun onDraw(canvas: Canvas) {
        val slide = current ?: return
        val old = previous
        val t = if (old == null) 1f else ((clock() - transitionStart).toFloat() / transitionMs).coerceIn(0f, 1f)
        if (old == null || t >= 1f) {
            dropPrevious()
            draw(canvas, slide, 1f)
        } else {
            drawTransition(canvas, old, slide, t)
        }
        val moving = motion && !paused && now() - slide.startedAt < slideMs + 5_000
        if (previous != null || moving) postInvalidateOnAnimation()
    }

    private fun drawTransition(canvas: Canvas, old: Slide, new: Slide, t: Float) {
        val e = t * t * (3 - 2 * t)
        val w = width.toFloat()
        val h = height.toFloat()
        when (transition) {
            Transition.SLIDE -> {
                val out = 1 - (1 - t) * (1 - t) * (1 - t)
                canvas.save(); canvas.translate(-direction * w * out * 0.35f, 0f)
                draw(canvas, old, 1f); canvas.restore()
                canvas.drawColor(Color.argb((140 * out).toInt(), 0, 0, 0))
                canvas.save(); canvas.translate(direction * w * (1 - out), 0f)
                canvas.clipRect(0f, 0f, w, h)
                draw(canvas, new, 1f); canvas.restore()
            }
            Transition.ZOOM -> {
                canvas.save(); canvas.scale(1 + 0.12f * e, 1 + 0.12f * e, w / 2, h / 2)
                draw(canvas, old, 1f); canvas.restore()
                canvas.save(); canvas.scale(1.12f - 0.12f * e, 1.12f - 0.12f * e, w / 2, h / 2)
                draw(canvas, new, e); canvas.restore()
            }
            Transition.BLACK -> if (t < 0.5f) draw(canvas, old, 1 - ease(t * 2)) else draw(canvas, new, ease(t * 2 - 1))
            else -> { draw(canvas, old, 1f); draw(canvas, new, e) }
        }
    }

    private fun ease(t: Float) = t * t * (3 - 2 * t)

    private fun draw(canvas: Canvas, slide: Slide, alpha: Float) {
        if (alpha <= 0.004f) return
        // One layer for the whole slide: fading its parts one by one would let them shine through.
        val layered = alpha < 1f
        if (layered) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (alpha * 255).toInt())
        val p = if (motion) ((now() - slide.startedAt).toFloat() / slideMs).coerceIn(0f, 1.3f) else 0.5f
        slide.frames.forEachIndexed { i, frame ->
            boxOf(i, slide.frames.size)
            canvas.save()
            canvas.clipRect(box)
            drawFrame(canvas, frame, slide.moves[i], p)
            canvas.restore()
        }
        if (layered) canvas.restore()
    }

    /** Two photos stand side by side on a wide screen and one above the other on a tall one. */
    private fun boxOf(index: Int, count: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(0f, 0f, w, h)
        if (count < 2) return
        val gap = GAP_DP * resources.displayMetrics.density / 2
        if (w >= h) {
            val left = (index == 0) != (layoutDirection == LAYOUT_DIRECTION_RTL)
            if (left) box.right = w / 2 - gap else box.left = w / 2 + gap
        } else {
            if (index == 0) box.bottom = h / 2 - gap else box.top = h / 2 + gap
        }
    }

    private fun drawFrame(canvas: Canvas, frame: Frame, move: Slide.Move, p: Float) {
        val progress = if (move.zoomIn) p else 1 - p
        if (frame.backdrop == null) {
            val zoom = if (motion) 1f + ZOOM * progress.coerceAtLeast(0f) else 1f
            place(canvas, frame.bitmap, cover = true, zoom, move.driftX * (p - 0.5f), move.driftY * (p - 0.5f))
        } else {
            place(canvas, frame.backdrop, cover = true, if (motion) 1.06f + 0.16f * progress.coerceAtLeast(0f) else 1.06f, move.driftX * (p - 0.5f), move.driftY * (p - 0.5f))
            // The whole photo, edge to edge, stands still: zooming in would cut it and zooming out
            // would leave thin strips beside it. Only the backdrop moves.
            place(canvas, frame.bitmap, cover = false, 1f, 0f, 0f)
        }
    }

    private fun place(canvas: Canvas, bitmap: android.graphics.Bitmap, cover: Boolean, zoom: Float, dx: Float, dy: Float) {
        if (bitmap.isRecycled) return
        val sx = box.width() / bitmap.width
        val sy = box.height() / bitmap.height
        val scale = (if (cover) max(sx, sy) else min(sx, sy)) * zoom.coerceAtLeast(if (cover) 1f else 0f)
        val spareX = box.width() - bitmap.width * scale
        val spareY = box.height() - bitmap.height * scale
        val focusY = if (cover) FOCUS_Y else 0.5f
        matrix.setScale(scale, scale)
        matrix.postTranslate(
            box.left + spareX * (0.5f + dx * 0.8f).coerceIn(0f, 1f),
            box.top + spareY * (focusY + dy * 0.6f).coerceIn(0f, 1f),
        )
        canvas.drawBitmap(bitmap, matrix, paint)
    }

    companion object {
        /** Tall photos that must be cropped lose more of the bottom than of the top. */
        const val FOCUS_Y = 0.38f
        private const val ZOOM = 0.09f
        private const val GAP_DP = 3f
    }
}
