package io.github.yayaya142.photoframe.show

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import io.github.yayaya142.photoframe.R

/** The buttons that a tap brings up. They leave by themselves. */
class ControlsView(
    context: Context,
    onPrevious: () -> Unit, onPlayPause: () -> Unit, onNext: () -> Unit, onFavorite: () -> Unit, onHide: () -> Unit, onSettings: () -> Unit,
) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private val playPause: ImageButton
    private val heart: ImageButton
    private val bar: LinearLayout
    private val message: LinearLayout
    private val messageText: TextView
    private val messageAction: TextView
    private val hideBar = Runnable { fade(bar, false) }
    private val hideMessage = Runnable { fade(message, false) }

    /** From the moment they start to appear until they start to leave. */
    var isOpen = false
        private set

    init {
        bar = pill().apply {
            // The order of player buttons is always previous, pause, next.
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(button(R.drawable.ic_prev, R.string.previous, onPrevious))
            playPause = button(R.drawable.ic_pause, R.string.pause, onPlayPause)
            addView(playPause)
            addView(button(R.drawable.ic_next, R.string.next, onNext))
            addView(View(context).apply { setBackgroundColor(0x33FFFFFF) }, LinearLayout.LayoutParams(dp.toInt().coerceAtLeast(1), (28 * dp).toInt()).apply { marginStart = (6 * dp).toInt(); marginEnd = marginStart })
            heart = button(R.drawable.ic_heart, R.string.favorite, onFavorite)
            addView(heart)
            addView(button(R.drawable.ic_hide, R.string.hide, onHide))
            addView(button(R.drawable.ic_settings, R.string.settings, onSettings).apply { id = R.id.settings_button })
        }
        messageText = label(Color.WHITE)
        messageAction = label(context.getColor(R.color.accent)).apply {
            background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, round(Color.WHITE))
            minHeight = (48 * dp).toInt()
        }
        message = pill().apply { addView(messageText); addView(messageAction) }
        addView(message, LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP))
        addView(bar, LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP))
    }

    /** Keeps away from the clock and from the edge where Android's own bars slide in. */
    fun place(atBottom: Boolean) {
        val margin = (40 * dp).toInt()
        for (view in listOf(bar, message)) view.layoutParams = LayoutParams(
            -2, -2, Gravity.CENTER_HORIZONTAL or if (atBottom) Gravity.BOTTOM else Gravity.TOP,
        ).apply { setMargins(margin / 4, margin, margin / 4, margin) }
    }

    fun setPaused(paused: Boolean) {
        playPause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        playPause.contentDescription = context.getString(if (paused) R.string.play else R.string.pause)
    }

    fun setFavorite(on: Boolean) {
        heart.setImageResource(if (on) R.drawable.ic_heart_on else R.drawable.ic_heart)
        heart.contentDescription = context.getString(if (on) R.string.favorite_remove else R.string.favorite)
        heart.tooltipText = heart.contentDescription
        heart.imageTintList = if (on) ColorStateList.valueOf(context.getColor(R.color.accent)) else null
    }

    fun open() {
        removeCallbacks(hideMessage); hideMessage.run()
        fade(bar, true)
        keepOpen()
    }

    fun close() { removeCallbacks(hideBar); hideBar.run() }
    fun keepOpen() { removeCallbacks(hideBar); postDelayed(hideBar, 5_000) }

    fun say(text: String, action: String? = null, onAction: () -> Unit = {}) {
        close()
        messageText.text = text
        messageAction.text = action
        messageAction.visibility = if (action == null) GONE else VISIBLE
        messageAction.setOnClickListener { removeCallbacks(hideMessage); hideMessage.run(); onAction() }
        fade(message, true)
        removeCallbacks(hideMessage); postDelayed(hideMessage, 6_000)
    }

    fun release() { removeCallbacks(hideBar); removeCallbacks(hideMessage) }

    private fun fade(view: View, show: Boolean) {
        if (view === bar) isOpen = show
        if (show) view.visibility = VISIBLE
        view.animate().cancel()
        view.animate().alpha(if (show) 1f else 0f).setDuration(180).withEndAction { if (!show) view.visibility = GONE }
    }

    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = 20 * dp }

    private fun pill() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = round(0xE0171412.toInt())
        setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
        visibility = GONE
        alpha = 0f
        isClickable = true
    }

    private fun label(color: Int) = TextView(context).apply {
        setTextColor(color); textSize = 16f; gravity = Gravity.CENTER_VERTICAL
        setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
    }

    private fun button(icon: Int, label: Int, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(label)
        tooltipText = contentDescription
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, round(Color.WHITE))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt())
        setOnClickListener { keepOpen(); action() }
    }
}
