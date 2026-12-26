package io.github.yayaya142.photoframe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import java.io.ByteArrayOutputStream
import kotlin.math.sin
import kotlin.random.Random

/** Landscapes painted by code, so no real photo is ever stored in the repository. */
object Painted {
    private val skies = listOf(
        0xFF24386B to 0xFFF6A36B, 0xFF3E7CB8 to 0xFFDDEFF7, 0xFF5B2A62 to 0xFFF27F6A, 0xFF0E2439 to 0xFF4A8FA8, 0xFFF3E3C3 to 0xFFF9F6EE,
    ).map { it.first.toInt() to it.second.toInt() }

    fun jpeg(seed: Int, w: Int, h: Int): ByteArray = ByteArrayOutputStream().also {
        bitmap(seed, w, h).compress(Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    private fun bitmap(seed: Int, w: Int, h: Int): Bitmap {
        val r = Random(seed)
        val (top, low) = skies[seed % skies.size]
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * .75f, top, low, Shader.TileMode.CLAMP)
        c.drawPaint(p)
        p.shader = null
        p.color = 0xFFFFF1D0.toInt()
        c.drawCircle(w * (.2f + .6f * r.nextFloat()), h * (.2f + .25f * r.nextFloat()), minOf(w, h) * .07f, p)
        for (layer in 0..3) {
            val hsv = FloatArray(3).also { Color.colorToHSV(top, it) }
            hsv[1] = (hsv[1] * .8f + .1f).coerceIn(0f, 1f); hsv[2] = .72f - layer * .17f
            p.color = Color.HSVToColor(hsv)
            val base = h * (.52f + layer * .12f)
            val f = 1.5f + r.nextFloat() * 2.5f
            val o = r.nextFloat() * 6
            val path = Path().apply {
                moveTo(0f, h.toFloat())
                for (i in 0..80) {
                    val x = i / 80f
                    lineTo(x * w, base - h * (.07f * sin(x * f * 3 + o) + .025f * sin(x * f * 9 + o * 2)))
                }
                lineTo(w.toFloat(), h.toFloat()); close()
            }
            c.drawPath(path, p)
        }
        return b
    }
}
