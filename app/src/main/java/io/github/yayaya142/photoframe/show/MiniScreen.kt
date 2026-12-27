package io.github.yayaya142.photoframe.show

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import io.github.yayaya142.photoframe.data.Look
import io.github.yayaya142.photoframe.data.Transition
import kotlin.math.roundToInt

/**
 * The slideshow in small. It holds the very same views, laid out for the whole screen and scaled
 * down, so a preview cannot differ from what the tablet will show.
 */
@SuppressLint("ViewConstructor")
class MiniScreen(context: Context, radius: Float) : ViewGroup(context) {
    val slides = SlideView(context).apply { ownsFrames = false; motion = false }
    val overlay = OverlayView(context)
    private val cover = View(context).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
    private val screen = context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setBackgroundColor(Color.BLACK)
        for (v in listOf(slides, cover, overlay)) addView(v)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }

    fun look(look: Look) = overlay.apply(look)

    fun show(slide: Slide, transition: Transition = Transition.NONE, ms: Long = 0) {
        slides.show(slide, transition, ms)
        overlay.setPhotos(slide.photos)
    }

    /** How dark the photos are: 0 as they are, 1 black. */
    fun dim(amount: Float) { cover.alpha = amount }

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent) = false

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        for (i in 0 until childCount) getChildAt(i).measure(
            MeasureSpec.makeMeasureSpec(screen.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(screen.height(), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(w, (w.toFloat() * screen.height() / screen.width()).roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val scale = (r - l).toFloat() / screen.width()
        for (i in 0 until childCount) getChildAt(i).apply {
            pivotX = 0f; pivotY = 0f; scaleX = scale; scaleY = scale
            layout(0, 0, screen.width(), screen.height())
        }
    }
}
