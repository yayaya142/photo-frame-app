package io.github.yayaya142.photoframe.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.github.yayaya142.photoframe.R
import io.github.yayaya142.photoframe.sync.SyncError
import kotlin.math.max
import kotlin.math.min

/** The few building blocks all screens are made of. */
class Kit(val context: Context) {
    val density = context.resources.displayMetrics.density
    fun dp(v: Number) = (v.toFloat() * density).toInt()
    fun color(id: Int) = context.getColor(id)
    fun str(id: Int, vararg args: Any) = context.getString(id, *args)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun text(value: CharSequence, size: Float = 16f, color: Int = R.color.text, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color(color))
        if (bold) typeface = medium
        setLineSpacing(0f, 1.12f)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    fun shape(color: Int, radius: Number) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() * density }

    fun pressable(color: Int, radius: Number): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), shape(color, radius), shape(Color.WHITE, radius))

    fun icon(id: Int, tint: Int = R.color.accent, size: Int = 24) = ImageView(context).apply {
        setImageResource(id); imageTintList = ColorStateList.valueOf(color(tint))
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun column(vararg children: View, block: LinearLayout.() -> Unit = {}) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; children.forEach { addView(it) }; block()
    }

    fun row(vararg children: View, block: LinearLayout.() -> Unit = {}) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; children.forEach { addView(it) }; block()
    }

    fun button(label: CharSequence, primary: Boolean = true, onClick: () -> Unit) = TextView(context).apply {
        text = label; textSize = 16f; typeface = medium; gravity = Gravity.CENTER
        setTextColor(if (primary) 0xFF241803.toInt() else color(R.color.text))
        background = pressable(color(if (primary) R.color.accent else R.color.field), 24)
        minHeight = dp(48); setPadding(dp(24), dp(10), dp(24), dp(10))
        setOnClickListener { onClick() }
        asButton()
    }

    fun iconButton(icon: Int, label: String, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(icon); scaleType = ImageView.ScaleType.CENTER
        background = pressable(Color.TRANSPARENT, 24)
        contentDescription = label; layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
        asButton()
    }

    fun card(vararg children: View) = column(*children) {
        background = shape(color(R.color.card), 20)
        clipToOutline = true
        setPadding(0, dp(6), 0, dp(6))
    }

    fun section(title: String, vararg children: View) = column(
        text(title, 14f, R.color.accent, bold = true).apply {
            setPadding(dp(20), dp(26), dp(20), dp(10))
            isAccessibilityHeading = true
        },
        card(*children),
    )

    /** Title and explanation, with something at the end of the line. */
    fun item(title: String, detail: TextView? = null, end: View? = null, onClick: (() -> Unit)? = null) = row {
        minimumHeight = dp(60)
        setPaddingRelative(dp(20), dp(12), dp(16), dp(12))
        addView(column(text(title, 17f)) { detail?.let { addView(it.apply { setPadding(0, dp(3), 0, 0) }) } }, LinearLayout.LayoutParams(0, -2, 1f))
        end?.let { addView(it, (it.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(-2, -2)).apply { marginStart = dp(16) }) }
        if (onClick != null) { background = pressable(Color.TRANSPARENT, 0); setOnClickListener { onClick() }; asButton() }
    }

    fun detail(value: CharSequence = "") = text(value, 14f, R.color.muted)

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    fun toggle(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val switch = Switch(context).apply {
            isChecked = checked; isClickable = false; isFocusable = false; background = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(color(R.color.accent), 0xFFC9CCD6.toInt()))
            trackTintList = ColorStateList(states, intArrayOf(0x80FFB866.toInt(), 0x60A3A7B5))
        }
        return item(title, detail?.let(::detail), switch) { switch.toggle(); onChange(switch.isChecked) }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name; info.isCheckable = true
                    @Suppress("DEPRECATION") // The replacement exists only on the newest versions.
                    info.isChecked = switch.isChecked
                }
            }
        }
    }

    /** All options in sight, one tap to choose. */
    fun <T> choice(title: String, options: List<Pair<T, String>>, selected: T, describe: ((T) -> String)? = null, onChange: (T) -> Unit): View {
        val info = describe?.let { detail(it(selected)) }
        val flow = Flow(context, dp(8))
        val chips = options.map { (value, label) ->
            TextView(context).apply {
                text = label; textSize = 15f; gravity = Gravity.CENTER; minHeight = dp(44); minWidth = dp(56)
                setPadding(dp(16), dp(8), dp(16), dp(8)); tag = value; asButton()
            }
        }
        fun paint(now: Any?) = chips.forEach { chip ->
            val on = chip.tag == now
            chip.isSelected = on
            chip.background = pressable(color(if (on) R.color.accent else R.color.field), 22)
            chip.setTextColor(if (on) 0xFF241803.toInt() else color(R.color.text))
            chip.typeface = if (on) medium else Typeface.DEFAULT
        }
        chips.forEach { chip ->
            flow.addView(chip)
            chip.setOnClickListener {
                @Suppress("UNCHECKED_CAST") val value = chip.tag as T
                paint(value); info?.text = describe?.invoke(value); onChange(value)
            }
        }
        paint(selected)
        return column(text(title, 17f), flow.apply { setPadding(0, dp(10), 0, dp(4)) }) {
            info?.let { addView(it.apply { setPadding(0, dp(4), 0, 0) }) }
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
    }

    /** A page that scrolls, stays clear of system bars and keyboard, and never grows too wide. */
    fun page(content: View, maxWidth: Int = 720, centered: Boolean = false): View {
        val holder = object : FrameLayout(context) {
            override fun onMeasure(w: Int, h: Int) {
                val side = max(dp(16), (MeasureSpec.getSize(w) - dp(maxWidth)) / 2)
                setPadding(side, paddingTop, side, paddingBottom)
                super.onMeasure(w, h)
            }
        }
        holder.addView(content, FrameLayout.LayoutParams(-1, -2, if (centered) Gravity.CENTER_VERTICAL else Gravity.TOP))
        return ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(color(R.color.background))
            addView(holder, ViewGroup.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { _, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                setPadding(i.left, i.top, i.right, i.bottom)
                holder.setPadding(holder.paddingLeft, dp(20), holder.paddingRight, dp(32))
                WindowInsets.CONSUMED
            }
        }
    }

    private fun View.asButton() {
        isFocusable = true
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }
}

/** Lays children in lines, in reading order. */
class Flow(context: Context, private val gap: Int) : ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        for (i in 0 until childCount) getChildAt(i).measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        setMeasuredDimension(width, arrange(width) { _, _, _ -> } + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        arrange(r - l) { v, x, y ->
            val left = if (rtl) (r - l) - x - v.measuredWidth else x
            v.layout(left, paddingTop + y, left + v.measuredWidth, paddingTop + y + v.measuredHeight)
        }
    }

    private inline fun arrange(width: Int, place: (View, Int, Int) -> Unit): Int {
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (x > 0 && x + v.measuredWidth > width) { x = 0; y += line + gap; line = 0 }
            place(v, x, y)
            x += v.measuredWidth + gap
            line = max(line, v.measuredHeight)
        }
        return y + line
    }
}

/** Album covers. As many columns as fit. */
class Grid(context: Context, private val cell: Int, private val gap: Int) : ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val columns = max(2, (width + gap) / (cell + gap))
        val w = (width - gap * (columns - 1)) / columns
        var height = 0
        for (row in 0 until (childCount + columns - 1) / columns) {
            var tallest = 0
            for (i in row * columns until min(childCount, (row + 1) * columns)) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                tallest = max(tallest, getChildAt(i).measuredHeight)
            }
            height += tallest + if (row > 0) gap else 0
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val columns = max(2, (width + gap) / (cell + gap))
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = 0
        for (row in 0 until (childCount + columns - 1) / columns) {
            var tallest = 0
            for (i in row * columns until min(childCount, (row + 1) * columns)) {
                val v = getChildAt(i)
                val x = (i % columns) * (v.measuredWidth + gap)
                val left = if (rtl) width - x - v.measuredWidth else x
                v.layout(left, y, left + v.measuredWidth, y + v.measuredHeight)
                tallest = max(tallest, v.measuredHeight)
            }
            y += tallest + gap
        }
    }
}

/** What a [SyncError] name means, in words a person can act on. */
fun message(context: Context, error: String): String = context.getString(
    when (SyncError.entries.firstOrNull { it.name == error }) {
        SyncError.OFFLINE -> R.string.err_offline
        SyncError.UNAVAILABLE -> R.string.err_unavailable
        SyncError.FORMAT -> R.string.err_format
        SyncError.PARTIAL -> R.string.err_partial
        SyncError.EMPTY -> R.string.err_empty
        SyncError.BIG_REMOVAL -> R.string.err_big_removal
        SyncError.PERMISSION -> R.string.err_permission
        SyncError.STORAGE -> R.string.err_storage
        SyncError.UNKNOWN, null -> R.string.err_unknown
    },
)

class SquareImage(context: Context) : ImageView(context) {
    override fun onMeasure(w: Int, h: Int) {
        val side = MeasureSpec.getSize(w)
        setMeasuredDimension(side, side)
    }
}
