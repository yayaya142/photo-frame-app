package io.github.yayaya142.photoframe.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.show.Blur
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.show.Scenes
import kotlin.math.max

/**
 * The colors of the screens. They come from one of the user's own photos, so no two frames look
 * alike and the settings feel like a part of the slideshow behind them.
 */
class Ambience(val photoId: String?, val backdrop: Bitmap, val accent: Int, val base: Int) {
    companion object {
        /** From a photo. Reads the disk. Null when the photo cannot be read. */
        fun of(context: Context, photo: Photo): Ambience? = runCatching {
            from(photo.id, Images.small(context, context.app.repo, photo, EDGE))
        }.getOrNull()

        val default: Ambience by lazy { from(null, Scenes.paint(0, EDGE, EDGE * 5 / 8), 0xFFFFCB96.toInt()) }

        private fun from(id: String?, small: Bitmap, fixed: Int? = null): Ambience {
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            val hue = hue(pixels)
            Blur.apply(pixels, small.width, small.height, radius = 9, brightness = .30f)
            val backdrop = Bitmap.createBitmap(pixels, small.width, small.height, Bitmap.Config.ARGB_8888)
            // A black and white photo gets a warm white, like the light above a picture.
            val accent = fixed ?: if (hue == null) 0xFFF1E4CF.toInt() else readable(hue)
            return Ambience(id, backdrop, accent, Color.HSVToColor(floatArrayOf(hue ?: 30f, if (hue == null) .10f else .38f, .085f)))
        }

        /** The hue most of the colorful pixels share. */
        internal fun hue(pixels: IntArray): Float? {
            val weight = FloatArray(BINS)
            val hsv = FloatArray(3)
            var total = 0f
            for (c in pixels) {
                Color.colorToHSV(c, hsv)
                val w = hsv[1] * hsv[1] * hsv[2]
                weight[(hsv[0] / 360f * BINS).toInt().coerceIn(0, BINS - 1)] += w
                total += w
            }
            if (total / max(1, pixels.size) < .012f) return null
            val best = (0 until BINS).maxBy { weight[it] + .5f * (weight[(it + 1) % BINS] + weight[(it + BINS - 1) % BINS]) }
            return (best + .5f) * 360f / BINS
        }

        /** Light enough to be read on the dark background, whatever the hue. */
        internal fun readable(hue: Float): Int {
            var saturation = .44f
            while (true) {
                val color = Color.HSVToColor(floatArrayOf(hue, saturation, 1f))
                if (saturation <= .05f || Color.luminance(color) >= .50f) return color
                saturation -= .03f
            }
        }

        private const val BINS = 24
        private const val EDGE = 96
    }
}
