package io.github.yayaya142.photoframe.show

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Landscapes drawn by code: what the previews show until there are real photos. */
object Scenes {
    private class Light(val top: Long, val middle: Long, val low: Long, val sun: Long, val far: Long, val near: Long)

    private val lights = listOf(
        Light(0xFF2B2A5C, 0xFFB4567A, 0xFFFFB27A, 0xFFFFE3B0, 0xFF8A4A78, 0xFF1C1433), // dusk
        Light(0xFF2F7FA8, 0xFF8CC7CF, 0xFFF6EBCB, 0xFFFFFBEA, 0xFF5E9FA6, 0xFF12383F), // morning
        Light(0xFF0A1330, 0xFF1D3566, 0xFF4C6E9C, 0xFFF2F4FF, 0xFF2A4775, 0xFF060B1C), // night
        Light(0xFFD9723C, 0xFFF2AE63, 0xFFFBE3B2, 0xFFFFF6DC, 0xFFC27B4E, 0xFF4A1F1A), // desert
    )
    val count get() = lights.size

    fun paint(index: Int, w: Int, h: Int): Bitmap {
        val light = lights[index % lights.size]
        val r = Random(index * 7 + 5)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * .72f, intArrayOf(light.top.toInt(), light.middle.toInt(), light.low.toInt()), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPaint(p)
        val size = min(w, h).toFloat()
        val x = w * (.28f + .44f * r.nextFloat())
        val y = h * (.24f + .14f * r.nextFloat())
        p.shader = RadialGradient(x, y, size * .5f, light.sun.toInt() and 0x66FFFFFF, light.sun.toInt() and 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawPaint(p)
        p.shader = null
        p.color = light.sun.toInt()
        canvas.drawCircle(x, y, size * .062f, p)
        for (layer in 0 until LAYERS) {
            val t = layer / (LAYERS - 1f)
            val base = h * (.50f + .40f * t)
            val far = mix(light.far.toInt(), light.near.toInt(), t)
            p.shader = LinearGradient(0f, base - h * .12f, 0f, base + h * .22f, far, mix(far, light.near.toInt(), .45f), Shader.TileMode.CLAMP)
            val waves = 1.4f + r.nextFloat() * 1.8f + t
            val shift = r.nextFloat() * 6
            val path = Path().apply {
                moveTo(0f, h.toFloat())
                for (i in 0..120) {
                    val u = i / 120f
                    lineTo(u * w, base - h * (.075f * sin(u * waves * 3 + shift) + .028f * sin(u * waves * 8 + shift * 2) + .008f * sin(u * waves * 23 + shift)))
                }
                lineTo(w.toFloat(), h.toFloat()); close()
            }
            canvas.drawPath(path, p)
        }
        return bitmap
    }

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    private const val LAYERS = 5
}
