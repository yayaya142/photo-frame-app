package io.github.yayaya142.photoframe.show

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import io.github.yayaya142.photoframe.data.Border
import io.github.yayaya142.photoframe.data.Motion
import io.github.yayaya142.photoframe.data.MotionStrength
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Tone
import io.github.yayaya142.photoframe.data.Transition
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** What is on the screen at one time: one photo, or two that share it. */
class Slide(val frames: List<Frame>) {
    val photos: List<Photo> get() = frames.map { it.photo }
    internal var moves: List<Move> = emptyList()
    internal var startedAt = 0L

    fun recycle() = frames.forEach { it.recycle() }

    /** How one photo moves, with a slight drift that is different for every photo. */
    internal class Move(val motion: Motion) {
        val sideX = if (Random.nextBoolean()) 1f else -1f
        val sideY = if (Random.nextBoolean()) 1f else -1f
        val driftX = Random.nextFloat() * 2 - 1
        val driftY = Random.nextFloat() * 2 - 1

        /** Zoom beyond the fit, and the way from the middle of the spare room (-.5) to its other end (.5). */
        fun at(p: Float, strength: MotionStrength): Triple<Float, Float, Float> {
            val amount = SlideView.ZOOM * strength.factor
            // Even a subtle walk has to get somewhere, and a lively one ends at the edge of the photo.
            val walk = (.35f + .55f * strength.factor).coerceAtMost(1.15f) * (p - .5f)
            val turn = 2 * PI.toFloat() * p
            return when (motion) {
                Motion.ZOOM_IN -> Triple(amount * p, driftX * (p - .5f), driftY * (p - .5f))
                Motion.ZOOM_OUT -> Triple(amount * (1 - p), driftX * (p - .5f), driftY * (p - .5f))
                Motion.SIDE -> Triple(amount, sideX * walk, 0f)
                Motion.RISE -> Triple(amount, 0f, sideY * walk)
                Motion.DIAGONAL -> Triple(amount, sideX * walk, sideY * walk)
                Motion.BREATHE -> Triple(amount * (1 - cos(turn)) / 2, 0f, 0f)
                Motion.FLOAT -> Triple(amount, sideX * cos(turn) * .45f, sin(turn) * .45f)
            }
        }
    }
}

/** Draws slides with transitions and motion. Idle (no redraws) whenever nothing moves. */
class SlideView(context: Context) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    /** Cuts the new slide out with a soft edge. */
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    private val turn = Matrix()
    private val path = Path()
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
    /** The motions that take turns. */
    var motions: Collection<Motion> = listOf(Motion.ZOOM_IN, Motion.ZOOM_OUT)
    var strength = MotionStrength.GENTLE
    var border = Border.NONE
        set(v) { if (field != v) { field = v; invalidate() } }
    var tone = Tone.NATURAL
        set(v) { if (field != v) { field = v; paint.colorFilter = filterOf(v); invalidate() } }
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
        current = slide.also { s -> s.startedAt = now(); s.moves = s.frames.map { Slide.Move(motions.random()) } }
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

    /** Which photo of the slide lies there. */
    fun frameAt(x: Float, y: Float): Int {
        val count = current?.frames?.size ?: 0
        for (i in 1 until count) { val b = boxOf(i, count); if (x >= b.left - 9 * density && x < b.right + 9 * density && y >= b.top - 9 * density && y < b.bottom + 9 * density) return i }
        return 0
    }

    /** The place of a photo of the slide on the screen. */
    fun placeOf(index: Int): RectF = RectF(boxOf(index, current?.frames?.size ?: 1))

    private val density = resources.displayMetrics.density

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
            Transition.PUSH -> {
                canvas.save(); canvas.translate(-direction * w * e, 0f); draw(canvas, old, 1f); canvas.restore()
                canvas.save(); canvas.translate(direction * w * (1 - e), 0f); draw(canvas, new, 1f); canvas.restore()
            }
            Transition.RISE -> {
                val out = 1 - (1 - t) * (1 - t) * (1 - t)
                canvas.save(); canvas.translate(0f, -h * out * .25f); draw(canvas, old, 1f); canvas.restore()
                canvas.drawColor(Color.argb((140 * out).toInt(), 0, 0, 0))
                canvas.save(); canvas.translate(0f, h * (1 - out)); draw(canvas, new, 1f); canvas.restore()
            }
            Transition.ZOOM -> {
                canvas.save(); canvas.scale(1 + 0.12f * e, 1 + 0.12f * e, w / 2, h / 2)
                draw(canvas, old, 1f); canvas.restore()
                canvas.save(); canvas.scale(1.12f - 0.12f * e, 1.12f - 0.12f * e, w / 2, h / 2)
                draw(canvas, new, e); canvas.restore()
            }
            Transition.WIPE -> {
                draw(canvas, old, 1f)
                // Slightly tilted, as light falls through a window.
                val soft = w * .30f
                val edge = -soft + (w + 2 * soft) * e
                masked(canvas, new, LinearGradient(edge - soft / 2, 0f, edge + soft / 2, soft * .35f, Color.BLACK, 0, Shader.TileMode.CLAMP))
            }
            Transition.CIRCLE -> {
                draw(canvas, old, 1f)
                val radius = max(1f, hypot(w, h) / 2 * 1.25f * e)
                if (e > .002f) masked(canvas, new, RadialGradient(w / 2, h / 2, radius, intArrayOf(Color.BLACK, Color.BLACK, 0), floatArrayOf(0f, .8f, 1f), Shader.TileMode.CLAMP))
            }
            Transition.DOORS -> {
                canvas.save(); canvas.scale(1.08f - .08f * e, 1.08f - .08f * e, w / 2, h / 2); draw(canvas, new, 1f); canvas.restore()
                canvas.drawColor(Color.argb((150 * (1 - e)).toInt(), 0, 0, 0))
                for (side in intArrayOf(-1, 1)) {
                    canvas.save(); canvas.translate(side * w / 2 * e, 0f)
                    if (side < 0) canvas.clipRect(0f, 0f, w / 2, h) else canvas.clipRect(w / 2, 0f, w, h)
                    draw(canvas, old, 1f); canvas.restore()
                }
            }
            Transition.BLINDS -> {
                draw(canvas, old, 1f)
                path.reset()
                val strip = w / BLINDS
                for (i in 0 until BLINDS) {
                    // One after the other, from the side the photo comes from.
                    val own = ease((t * 1.8f - .8f * i / (BLINDS - 1)).coerceIn(0f, 1f))
                    if (own > 0f) path.addRect(i * strip, 0f, i * strip + strip * own + if (own == 1f) 1f else 0f, h, Path.Direction.CW)
                }
                canvas.save(); canvas.clipPath(path); draw(canvas, new, 1f); canvas.restore()
            }
            Transition.FLIP -> {
                val first = t < .5f
                val angle = PI.toFloat() * if (first) e else e - 1
                // Edge on, there is nothing to see.
                if (cos(angle) > .01f && turned(w, h, angle)) {
                    // A little farther away in the middle of the turn, so nothing sticks out.
                    val far = 1 - .22f * sin(e * PI.toFloat())
                    canvas.save(); canvas.scale(far, far, w / 2, h / 2); canvas.concat(turn)
                    canvas.clipRect(0f, 0f, w, h)
                    draw(canvas, if (first) old else new, 1f); canvas.restore()
                }
            }
            Transition.BLACK -> if (t < 0.5f) draw(canvas, old, 1 - ease(t * 2)) else draw(canvas, new, ease(t * 2 - 1))
            Transition.FADE, Transition.NONE -> { draw(canvas, old, 1f); draw(canvas, new, e) }
        }
    }

    /** The screen turned around its upright axis, seen from a distance of two screens. */
    private fun turned(w: Float, h: Float, angle: Float): Boolean {
        val distance = 2 * w
        val flat = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        val seen = FloatArray(8)
        for (i in 0 until 8 step 2) {
            val x = flat[i] - w / 2
            val near = distance / (distance + x * sin(angle))
            seen[i] = w / 2 + x * cos(angle) * near
            seen[i + 1] = h / 2 + (flat[i + 1] - h / 2) * near
        }
        return turn.setPolyToPoly(flat, 0, seen, 0, 4)
    }

    private fun masked(canvas: Canvas, slide: Slide, shape: Shader) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.saveLayer(0f, 0f, w, h, null)
        draw(canvas, slide, 1f)
        mask.shader = shape
        canvas.drawRect(0f, 0f, w, h, mask)
        canvas.restore()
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
            surround(canvas)
            drawFrame(canvas, frame, slide.moves[i], p)
            canvas.restore()
            if (border == Border.MAT) {
                line.strokeWidth = max(1f, density); line.color = 0x59FFFFFF
                canvas.drawRect(box, line)
            }
        }
        if (layered) canvas.restore()
    }

    /** Leaves room around the photo when a border is chosen, and cuts the rest off. */
    private fun surround(canvas: Canvas) {
        val base = min(width, height)
        when (border) {
            Border.NONE -> canvas.clipRect(box)
            Border.ROUNDED -> {
                box.inset(base * .012f, base * .012f)
                path.reset(); path.addRoundRect(box, base * .03f, base * .03f, Path.Direction.CW)
                canvas.clipPath(path)
            }
            Border.MAT -> {
                canvas.clipRect(box)
                canvas.drawColor(MAT)
                box.inset(base * .05f, base * .05f)
                canvas.clipRect(box)
            }
        }
    }

    /** Two photos stand side by side on a wide screen and one above the other on a tall one. */
    private fun boxOf(index: Int, count: Int): RectF {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(0f, 0f, w, h)
        if (count < 2) return box
        val gap = if (border == Border.NONE) GAP_DP * density / 2 else 0f
        if (w >= h) {
            val left = (index == 0) != (layoutDirection == LAYOUT_DIRECTION_RTL)
            if (left) box.right = w / 2 - gap else box.left = w / 2 + gap
        } else {
            if (index == 0) box.bottom = h / 2 - gap else box.top = h / 2 + gap
        }
        return box
    }

    private fun drawFrame(canvas: Canvas, frame: Frame, move: Slide.Move, p: Float) {
        val (zoom, dx, dy) = if (motion) move.at(p, strength) else Triple(0f, 0f, 0f)
        if (frame.backdrop == null) {
            place(canvas, frame.bitmap, cover = true, 1f + zoom.coerceAtLeast(0f), dx, dy)
        } else {
            place(canvas, frame.backdrop, cover = true, 1.06f + 1.8f * zoom.coerceAtLeast(0f), dx, dy)
            // The whole photo, edge to edge, stands still: zooming in would cut it and zooming out
            // would leave thin strips beside it. Only the backdrop moves.
            place(canvas, frame.bitmap, cover = false, 1f, 0f, 0f)
        }
    }

    private fun place(canvas: Canvas, bitmap: Bitmap, cover: Boolean, zoom: Float, dx: Float, dy: Float) {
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
        internal const val ZOOM = 0.09f
        private const val BLINDS = 9
        /** The card around a photo in a gallery, dark so that the frame does not light up a room. */
        private const val MAT = 0xFF1B1917.toInt()

        fun filterOf(tone: Tone): ColorMatrixColorFilter? = when (tone) {
            Tone.NATURAL -> null
            Tone.WARM -> ColorMatrix(floatArrayOf(1.06f, .02f, 0f, 0f, 4f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, .84f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            // Paler, with lifted shadows, like a print that hung in the sun.
            Tone.SOFT -> ColorMatrix().apply { setSaturation(.72f); postConcat(ColorMatrix(floatArrayOf(.88f, 0f, 0f, 0f, 22f, 0f, .88f, 0f, 0f, 20f, 0f, 0f, .88f, 0f, 18f, 0f, 0f, 0f, 1f, 0f))) }
            Tone.SEPIA -> ColorMatrix(floatArrayOf(.393f, .769f, .189f, 0f, -8f, .349f, .686f, .168f, 0f, -8f, .272f, .534f, .131f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))
            Tone.BLACK_WHITE -> ColorMatrix().apply { setSaturation(0f) }
        }?.let(::ColorMatrixColorFilter)
        private const val GAP_DP = 3f
    }
}
