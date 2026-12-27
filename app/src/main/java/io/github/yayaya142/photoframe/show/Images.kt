package io.github.yayaya142.photoframe.show

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.Size
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.PhotoRepository
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A decoded photo. [backdrop] is set when the photo does not fill its box. */
class Frame(val photo: Photo, val bitmap: Bitmap, val backdrop: Bitmap?) {
    fun recycle() { bitmap.recycle(); backdrop?.recycle() }
}

/** Decoding, always straight to the size that is needed: a full-size photo never enters memory. */
object Images {
    /** Off only where the result is drawn in software (screenshots in unit tests). */
    var hardware = true
    /** Room for the slow zoom, so it does not have to stretch pixels much. */
    private const val PAN_ROOM = 1.25f
    private const val BACKDROP_EDGE = 120

    /** The size photos are stored in: sharp in both orientations, modest on weak tablets. */
    fun cacheEdge(context: Context): Int {
        val m = context.resources.displayMetrics
        val edge = max(m.widthPixels, m.heightPixels).let { if (it <= 1366) it * 5 / 4 else it }
        return edge.coerceIn(1280, if (isWeak(context)) 1920 else 2560)
    }

    fun isWeak(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return am.isLowRamDevice || info.totalMem < 2_600_000_000L
    }

    fun isImage(file: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return o.outWidth > 0 && o.outHeight > 0
    }

    /** Part of the photo that is lost when it is made to cover the box. */
    fun cropLoss(w: Int, h: Int, boxW: Int, boxH: Int): Float {
        val a = w.toFloat() / h
        val b = boxW.toFloat() / boxH
        return 1 - min(a / b, b / a)
    }

    /**
     * @param maxCrop how much may be cut off to fill the box before the whole photo is shown on
     * a blurred backdrop instead.
     */
    fun load(context: Context, repo: PhotoRepository, photo: Photo, boxW: Int, boxH: Int, maxCrop: Float): Frame {
        var cover = true
        val bitmap = decode(context, repo, photo, hardware) { w, h ->
            cover = cropLoss(w, h, boxW, boxH) <= maxCrop
            if (cover) {
                val scale = min(1f, max(boxW.toFloat() / w, boxH.toFloat() / h) * 1.06f)
                Target(w, h, scale, (boxW * PAN_ROOM).roundToInt(), (boxH * PAN_ROOM).roundToInt())
            } else {
                Target(w, h, min(1f, min(boxW.toFloat() / w, boxH.toFloat() / h)))
            }
        }
        if (cover) return Frame(photo, bitmap, null)
        return try {
            Frame(photo, bitmap, backdrop(context, repo, photo, boxW, boxH))
        } catch (e: Exception) {
            bitmap.recycle()
            throw e
        }
    }

    /** The whole photo, small. */
    fun small(context: Context, repo: PhotoRepository, photo: Photo, edge: Int, hardware: Boolean = false): Bitmap =
        decode(context, repo, photo, hardware) { w, h -> Target(w, h, min(1f, edge.toFloat() / max(w, h))) }

    private class Target(val w: Int, val h: Int, scale: Float, val maxW: Int = Int.MAX_VALUE, val maxH: Int = Int.MAX_VALUE) {
        val outW = max(1, (w * scale).roundToInt())
        val outH = max(1, (h * scale).roundToInt())
    }

    private fun decode(
        context: Context, repo: PhotoRepository, photo: Photo, hardware: Boolean, target: (Int, Int) -> Target,
    ): Bitmap {
        val source = if (photo.isLocal) ImageDecoder.createSource(context.contentResolver, Uri.parse(photo.url))
        else ImageDecoder.createSource(repo.fileOf(photo) ?: throw IOException("Photo is not stored"))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size: Size = info.size
            val t = target(size.width, size.height)
            decoder.setTargetSize(t.outW, t.outH)
            if (t.outW > t.maxW || t.outH > t.maxH) {
                val w = min(t.outW, t.maxW)
                val h = min(t.outH, t.maxH)
                val x = (t.outW - w) / 2
                // People stand in the upper part of a tall photo more often than in the lower.
                val y = ((t.outH - h) * SlideView.FOCUS_Y).roundToInt()
                decoder.crop = Rect(x, y, x + w, y + h)
            }
            decoder.allocator = if (hardware) ImageDecoder.ALLOCATOR_DEFAULT else ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_DEFAULT
        }
    }

    private fun backdrop(context: Context, repo: PhotoRepository, photo: Photo, boxW: Int, boxH: Int): Bitmap {
        val scale = BACKDROP_EDGE.toFloat() / max(boxW, boxH)
        val w = max(8, (boxW * scale).roundToInt())
        val h = max(8, (boxH * scale).roundToInt())
        val small = decode(context, repo, photo, hardware = false) { pw, ph ->
            Target(pw, ph, max(w.toFloat() / pw, h.toFloat() / ph), w, h)
        }
        return blurred(small)
    }

    /** Consumes [small]. */
    fun blurred(small: Bitmap): Bitmap {
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        Blur.apply(pixels, small.width, small.height, radius = 7, brightness = 0.62f)
        return Bitmap.createBitmap(pixels, small.width, small.height, Bitmap.Config.ARGB_8888).also { small.recycle() }
    }
}

/** Three box blurs look like a gaussian one, and work on Android 11, which has no RenderEffect. */
object Blur {
    fun apply(pixels: IntArray, w: Int, h: Int, radius: Int, brightness: Float) {
        var a = pixels
        var b = IntArray(pixels.size)
        repeat(3) {
            pass(a, b, w, h, radius, true); val t = a; a = b; b = t
            pass(a, b, w, h, radius, false); val u = a; a = b; b = u
        }
        for (i in pixels.indices) {
            val c = a[i]
            val r = ((c shr 16 and 255) * brightness).toInt()
            val g = ((c shr 8 and 255) * brightness).toInt()
            val l = ((c and 255) * brightness).toInt()
            pixels[i] = (255 shl 24) or (r shl 16) or (g shl 8) or l
        }
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val length = if (horizontal) w else h
        val step = if (horizontal) 1 else w
        val n = radius * 2 + 1
        for (line in 0 until lines) {
            val base = if (horizontal) line * w else line
            fun at(i: Int) = src[base + i.coerceIn(0, length - 1) * step]
            var r = 0; var g = 0; var b = 0
            for (i in -radius..radius) { val c = at(i); r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255 }
            for (i in 0 until length) {
                dst[base + i * step] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
                val add = at(i + radius + 1)
                val sub = at(i - radius)
                r += (add shr 16 and 255) - (sub shr 16 and 255)
                g += (add shr 8 and 255) - (sub shr 8 and 255)
                b += (add and 255) - (sub and 255)
            }
        }
    }
}
