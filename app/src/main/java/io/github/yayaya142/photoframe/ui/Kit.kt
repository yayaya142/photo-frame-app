package io.github.yayaya142.photoframe.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.format.DateFormat
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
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
import kotlin.random.Random

/** The few building blocks all screens are made of, in the colors of [ambience]. */
class Kit(val context: Context, val ambience: Ambience = Ambience.default) {
    val density = context.resources.displayMetrics.density
    val wide = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    fun dp(v: Number) = (v.toFloat() * density).toInt()
    fun color(id: Int) = when (id) {
        R.color.accent -> ambience.accent
        R.color.background -> ambience.base
        R.color.card -> 0x17FFFFFF
        R.color.field -> 0x24FFFFFF
        R.color.muted -> 0xC2FFFFFF.toInt()
        else -> context.getColor(id)
    }
    val onAccent = 0xFF15110C.toInt()
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val lettering: Typeface = context.resources.getFont(R.font.marcellus)

    fun text(value: CharSequence, size: Float = 16f, color: Int = R.color.text, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color(color))
        if (bold) typeface = medium
        setLineSpacing(0f, 1.12f)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }

    /** Lettering like that of a plaque beside a picture. */
    fun heading(value: CharSequence, size: Float) = text(value, size).apply { typeface = lettering; setLineSpacing(0f, 1f); isAccessibilityHeading = true }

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
        setTextColor(if (primary) onAccent else color(R.color.text))
        background = pressable(color(if (primary) R.color.accent else R.color.field), 14)
        minHeight = dp(50); setPadding(dp(22), dp(10), dp(22), dp(10))
        setOnClickListener { onClick() }
        asButton()
    }

    fun iconButton(icon: Int, label: String, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(icon); scaleType = ImageView.ScaleType.CENTER
        background = pressable(color(R.color.field), 14)
        contentDescription = label; layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
        asButton()
    }

    fun card(vararg children: View) = column(*children) { background = shape(color(R.color.card), 18) }

    fun section(title: String, vararg children: View) = column {
        addView(View(context).apply { setBackgroundColor(0x2EFFFFFF) }, LinearLayout.LayoutParams(-1, max(1, dp(1))).apply { topMargin = dp(30) })
        addView(heading(title, 27f).apply { setPadding(0, dp(24), 0, dp(6)) })
        children.forEach { addView(it) }
    }

    /** Title and explanation, with something at the end of the line. */
    fun item(title: String, detail: TextView? = null, end: View? = null, onClick: (() -> Unit)? = null) = row {
        minimumHeight = dp(64)
        setPadding(0, dp(12), 0, dp(12))
        addView(column(text(title, 17f)) { detail?.let { addView(it.apply { setPadding(0, dp(3), 0, 0) }) } }, LinearLayout.LayoutParams(0, -2, 1f))
        end?.let { addView(it, (it.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(-2, -2)).apply { marginStart = dp(16) }) }
        if (onClick != null) { background = pressable(Color.TRANSPARENT, 12); setOnClickListener { onClick() }; asButton() }
    }

    fun detail(value: CharSequence = "") = text(value, 14f, R.color.muted)

    fun toggle(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val switch = Toggle(context, color(R.color.accent), onAccent).apply { isOn = checked }
        return item(title, detail?.let(::detail), switch) { switch.isOn = !switch.isOn; onChange(switch.isOn) }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name; info.isCheckable = true
                    @Suppress("DEPRECATION") // The replacement exists only on the newest versions.
                    info.isChecked = switch.isOn
                }
            }
        }
    }

    /** Options as pictures of what they do. [columns] is for a wide screen; an upright one fits more. */
    fun <T> gallery(
        title: String, options: List<Pair<T, String>>, selected: T, columns: Int,
        describe: ((T) -> String)? = null, thumb: (T) -> View, onChange: (T) -> Unit,
    ): View {
        val info = describe?.let { detail(it(selected)) }
        val grid = Grid(context, 0, dp(12), if (wide) columns else max(4, min(6, options.size)))
        val cells = options.map { (value, label) -> Cell(value, label, thumb(value)) }
        cells.forEach { cell ->
            grid.addView(cell.view)
            cell.view.setOnClickListener {
                cells.forEach { it.mark(it === cell) }
                info?.text = describe?.invoke(cell.value); onChange(cell.value)
            }
        }
        cells.forEach { it.mark(it.value == selected) }
        return column(text(title, 17f), grid.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) } }) {
            info?.let { addView(it.apply { setPadding(0, dp(4), 0, 0) }) }
            setPadding(0, dp(14), 0, dp(14))
        }
    }

    private inner class Cell<T>(val value: T, private val label: String, thumb: View) {
        private val frame = FrameLayout(context).apply { setPadding(dp(5), dp(5), dp(5), dp(5)); addView(thumb, FrameLayout.LayoutParams(-1, -2)) }
        private val name = text(label, 15f).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(dp(2), dp(7), dp(2), dp(4)) }
        val view = column(frame, name).apply { asButton(); foreground = pressable(Color.TRANSPARENT, 16) }

        fun mark(on: Boolean, checked: Boolean = false) {
            view.isSelected = on
            frame.background = GradientDrawable().apply { cornerRadius = dp(15).toFloat(); setStroke(dp(if (on) 3 else 1), if (on) color(R.color.accent) else 0x33FFFFFF) }
            name.text = if (on && checked) "✓ $label" else label
            name.setTextColor(color(if (on) R.color.accent else R.color.muted))
            name.typeface = if (on) medium else Typeface.DEFAULT
        }
    }

    /**
     * Pictures of which any number can be chosen, but at least one. [alone] is a choice that rules
     * out all others, and is what remains when the last of them is taken away.
     */
    fun <T> manyOf(
        title: String, options: List<Pair<T, String>>, selected: Set<T>, columns: Int, alone: T? = null,
        describe: (Int) -> String, thumb: (T) -> View, onChange: (Set<T>, touched: T?) -> Unit,
    ): View {
        var chosen = selected
        val every = options.map { it.first }.filter { it != alone }.toSet()
        val info = detail()
        val all = button("", primary = false) {}.apply { minHeight = dp(48); textSize = 15f; setPadding(dp(16), dp(6), dp(16), dp(6)) }
        val grid = Grid(context, 0, dp(12), if (wide) columns else max(4, min(6, options.size)))
        val cells = options.map { (value, label) -> Cell(value, label, thumb(value)) }
        fun paint() {
            cells.forEach { it.mark(it.value in chosen, checked = true) }
            info.text = describe(chosen.count { it != alone })
            all.text = context.getString(if (chosen.containsAll(every)) R.string.select_none else R.string.select_all)
        }
        fun choose(now: Set<T>, touched: T?) { chosen = now; paint(); onChange(now, touched) }
        cells.forEach { cell ->
            grid.addView(cell.view)
            cell.view.setOnClickListener {
                val v = cell.value
                choose(when {
                    v == alone -> setOf(v)
                    v !in chosen -> chosen - setOfNotNull(alone) + v
                    chosen.size > 1 -> chosen - v
                    else -> setOf(alone ?: v)
                }, v)
            }
        }
        all.setOnClickListener { choose(if (chosen.containsAll(every)) setOf(alone ?: options.first().first) else every, null) }
        paint()
        val head = row {
            addView(column(text(title, 17f), info.apply { setPadding(0, dp(3), 0, 0) }), LinearLayout.LayoutParams(0, -2, 1f))
            addView(all, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        }
        return column(head, grid.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) } }) { setPadding(0, dp(14), 0, dp(14)) }
    }

    class Choice<T>(val value: T, val title: String, val detail: String)

    /** One of several, each with a sentence that explains it. */
    fun <T> choices(title: String, options: List<Choice<T>>, selected: T, onChange: (T) -> Unit): View {
        val list = column { background = shape(color(R.color.card), 16); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val rows = options.map { option ->
            val name = text(option.title, 16f, bold = true)
            val about = text(option.detail, 14f)
            option to column(name, about) { setPadding(dp(16), dp(10), dp(16), dp(11)); asButton() }.also { row ->
                list.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
        }
        fun paint(now: T) = rows.forEach { (option, row) ->
            val on = option.value == now
            row.isSelected = on
            row.background = pressable(if (on) color(R.color.accent) else Color.TRANSPARENT, 12)
            (row.getChildAt(0) as TextView).setTextColor(if (on) onAccent else color(R.color.text))
            (row.getChildAt(1) as TextView).setTextColor(if (on) onAccent else color(R.color.muted))
        }
        rows.forEach { (option, row) -> row.setOnClickListener { paint(option.value); onChange(option.value) } }
        paint(selected)
        return column(text(title, 17f), list.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) } }) { setPadding(0, dp(14), 0, dp(14)) }
    }

    class Stop<T>(val value: T, val label: String, val below: String? = null, val spoken: String = label)

    /** Steps along one bar, for amounts. */
    fun <T> steps(title: String, stops: List<Stop<T>>, selected: T, describe: (T) -> String, onChange: (T) -> Unit): View {
        val info = detail(describe(selected))
        val bar = LinearLayout(context).apply { background = shape(color(R.color.card), 16); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val cells = stops.map { stop ->
            val top = text(stop.label, 16f, bold = true).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; maxLines = 1 }
            val below = stop.below?.let { text(it, 12f).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; maxLines = 1 } }
            column(top) { below?.let(::addView); gravity = Gravity.CENTER; minimumHeight = dp(52); contentDescription = stop.spoken; asButton() }
        }
        fun paint(now: T) = cells.forEachIndexed { i, cell ->
            val on = stops[i].value == now
            cell.isSelected = on
            cell.background = pressable(if (on) color(R.color.accent) else Color.TRANSPARENT, 12)
            for (k in 0 until cell.childCount) (cell.getChildAt(k) as TextView).setTextColor(if (on) onAccent else color(if (k == 0) R.color.text else R.color.muted))
        }
        cells.forEachIndexed { i, cell ->
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
            cell.setOnClickListener { stops[i].value.let { paint(it); info.text = describe(it); onChange(it) } }
        }
        paint(selected)
        return column(text(title, 17f), info.apply { setPadding(0, dp(3), 0, dp(12)) }, bar) { setPadding(0, dp(14), 0, dp(14)) }
    }

    /** Width of a framed screen above the content, so that it leaves most of the height to it. */
    fun uprightFrame(max: Int): Int = context.resources.displayMetrics.let { min(dp(max), (it.heightPixels * .36f * it.widthPixels / it.heightPixels).toInt()) }

    /** A picture frame around a small screen. */
    fun framed(screen: View): View = PictureFrame(context).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF3A3734.toInt(), 0xFF151312.toInt(), 0xFF070606.toInt())).apply {
            cornerRadius = dp(12).toFloat(); setStroke(max(1, dp(1)), 0x4DFFFFFF)
        }
        elevation = dp(18).toFloat()
        setPadding(dp(11), dp(11), dp(11), dp(11))
        addView(screen, FrameLayout.LayoutParams(-1, -2))
    }

    /**
     * A picture at the side (or on top of an upright screen) that stays, and content that scrolls.
     * Without [pane] the content has the page for itself.
     */
    fun page(pane: View?, content: View, maxWidth: Int = 720, centered: Boolean = false): View {
        val holder = object : FrameLayout(context) {
            override fun onMeasure(w: Int, h: Int) {
                val side = max(dp(28), (MeasureSpec.getSize(w) - dp(maxWidth)) / 2)
                setPadding(if (pane != null && wide) max(dp(8), side - dp(20)) else side, dp(28), max(dp(36), side), dp(40))
                super.onMeasure(w, h)
            }
        }
        holder.addView(content, FrameLayout.LayoutParams(-1, -2, if (centered) Gravity.CENTER_VERTICAL else Gravity.TOP))
        val scroll = ScrollView(context).apply {
            id = R.id.page_scroll
            isFillViewport = true
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(28))
            isVerticalScrollBarEnabled = false
            addView(holder, ViewGroup.LayoutParams(-1, -2))
        }
        val split = LinearLayout(context).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (pane != null) {
                if (wide) {
                    val fixed = object : ScrollView(context) {
                        /** On a low screen the picture gets smaller, so that the buttons below it stay in sight. */
                        override fun onMeasure(w: Int, h: Int) {
                            val frame = pane.find()
                            frame?.limit(Int.MAX_VALUE)
                            super.onMeasure(w, h)
                            val over = getChildAt(0).measuredHeight - (measuredHeight - paddingTop - paddingBottom)
                            if (frame == null || over <= 0) return
                            frame.limit(max(frame.measuredHeight - over, frame.measuredHeight * 3 / 5))
                            super.onMeasure(w, h)
                        }

                        private fun View.find(): PictureFrame? = this as? PictureFrame
                            ?: (this as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it).find() } }
                    }.apply {
                        isFillViewport = true; isVerticalScrollBarEnabled = false
                        addView(FrameLayout(context).apply {
                            clipChildren = false; clipToPadding = false
                            setPadding(dp(36), dp(28), dp(28), dp(28)); addView(pane, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
                        })
                    }
                    addView(fixed, LinearLayout.LayoutParams(0, -1, .42f))
                } else addView(FrameLayout(context).apply { clipChildren = false; clipToPadding = false; setPadding(dp(28), dp(28), dp(28), dp(12)); addView(pane) }, LinearLayout.LayoutParams(-1, -2))
            }
            addView(scroll, if (wide) LinearLayout.LayoutParams(0, -1, .58f) else LinearLayout.LayoutParams(-1, 0, 1f))
        }
        return FrameLayout(context).apply {
            background = Backdrop(ambience)
            addView(split, FrameLayout.LayoutParams(-1, -1))
            setOnApplyWindowInsetsListener { _, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                // Beside a keyboard an upright screen has room for the text only.
                if (pane != null && !wide) split.getChildAt(0).visibility = if (insets.isVisible(WindowInsets.Type.ime())) View.GONE else View.VISIBLE
                split.setPadding(i.left, i.top, i.right, i.bottom)
                WindowInsets.CONSUMED
            }
        }
    }

    private fun View.asButton() {
        isFocusable = true
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }
}

/** The photo the page was opened over, out of focus and nearly dark. */
private class Backdrop(private val ambience: Ambience) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val target = RectF()

    override fun draw(canvas: Canvas) {
        val b = ambience.backdrop
        val scale = max(bounds.width().toFloat() / b.width, bounds.height().toFloat() / b.height) * 1.1f
        val w = b.width * scale; val h = b.height * scale
        target.set(bounds.exactCenterX() - w / 2, bounds.exactCenterY() - h / 2, bounds.exactCenterX() + w / 2, bounds.exactCenterY() + h / 2)
        canvas.drawColor(ambience.base)
        canvas.drawBitmap(b, null, target, paint)
        canvas.drawColor(ambience.base and 0x00FFFFFF or 0x55000000)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

/** A switch in the colors of the page. */
@SuppressLint("ViewConstructor")
class Toggle(context: Context, private val accent: Int, private val onAccent: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density
    private var at = 0f
    private var motion: ValueAnimator? = null

    var isOn = false
        set(value) {
            if (field == value) return
            field = value
            motion?.cancel()
            if (!isLaidOut) { at = if (value) 1f else 0f; return }
            motion = ValueAnimator.ofFloat(at, if (value) 1f else 0f).setDuration(160).apply { addUpdateListener { at = it.animatedValue as Float; invalidate() }; start() }
        }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((54 * dp).toInt(), (32 * dp).toInt())

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        paint.color = if (at > .5f) accent else 0x2EFFFFFF
        canvas.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
        paint.color = if (at > .5f) onAccent else 0xE6FFFFFF.toInt()
        canvas.drawCircle(h / 2 + (w - h) * at, h / 2, h / 2 - (6 - 2 * at) * dp, paint)
    }
}

/** From noon to noon, with the hours of the night drawn as night. */
@SuppressLint("ViewConstructor")
class NightBar(private val kit: Kit, private val from: () -> Int, private val to: () -> Int) : View(kit.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = kit.density
    private val clip = Path()
    private val h24 = DateFormat.is24HourFormat(kit.context)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (78 * dp).toInt())

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val bar = 52 * dp
        canvas.save()
        clip.reset(); clip.addRoundRect(0f, 0f, w, bar, 16 * dp, 16 * dp, Path.Direction.CW)
        canvas.clipPath(clip)
        paint.color = kit.ambience.accent; paint.alpha = 215
        canvas.drawRect(0f, 0f, w, bar, paint)
        fun x(minute: Int) = (minute - NOON + DAY) % DAY * w / DAY
        val a = x(from()); val b = x(to())
        // A night that crosses noon (someone who works nights) is drawn in two parts.
        for ((l, r) in if (a <= b) listOf(a to b) else listOf(a to w, 0f to b)) {
            paint.color = 0xFF0B0D18.toInt()
            canvas.drawRect(l, 0f, r, bar, paint)
            paint.color = 0xB3FFFFFF.toInt()
            val stars = Random(4)
            repeat(46) {
                val sx = stars.nextFloat() * w; val sy = (.12f + .76f * stars.nextFloat()) * bar; val size = (.5f + stars.nextFloat()) * dp
                if (sx > l + 3 * dp && sx < r - 3 * dp) canvas.drawCircle(sx, sy, size, paint)
            }
            if (r - l > 60 * dp) {
                paint.color = 0xFFF4EFDF.toInt(); canvas.drawCircle((l + r) / 2, bar / 2, 11 * dp, paint)
                paint.color = 0xFF0B0D18.toInt(); canvas.drawCircle((l + r) / 2 + 6 * dp, bar / 2 - 3 * dp, 10 * dp, paint)
            }
        }
        canvas.restore()
        paint.color = kit.color(R.color.muted); paint.textSize = 12 * resources.displayMetrics.scaledDensityCompat()
        val names = if (h24) listOf("12:00", "18:00", "0:00", "6:00", "12:00") else listOf("Noon", "6 PM", "Midnight", "6 AM", "Noon")
        names.forEachIndexed { i, name ->
            paint.textAlign = when (i) { 0 -> Paint.Align.LEFT; 4 -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
            canvas.drawText(name, w * i / 4, bar + 19 * dp, paint)
        }
    }

    private fun DisplayMetrics.scaledDensityCompat() = density * resources.configuration.fontScale

    private companion object { const val DAY = 24 * 60; const val NOON = 12 * 60 }
}

/** How full something is. */
@SuppressLint("ViewConstructor")
class Meter(private val kit: Kit) : View(kit.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var value = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), kit.dp(6))
    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = kit.color(R.color.field); canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        if (value > 0) { paint.color = kit.ambience.accent; canvas.drawRoundRect(0f, 0f, max(height.toFloat(), width * value.coerceAtMost(1f)), height.toFloat(), r, r, paint) }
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

/** Equal cells: [fixed] in a line, or as many as fit. */
class Grid(context: Context, private val cell: Int, private val gap: Int, private val fixed: Int = 0) : ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val columns = if (fixed > 0) fixed else max(2, (width + gap) / (cell + gap))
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
        val columns = if (fixed > 0) fixed else max(2, (width + gap) / (cell + gap))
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
        SyncError.SIGN_IN -> R.string.err_sign_in
        SyncError.NOT_APPROVED -> R.string.err_not_approved
        SyncError.NO_ALBUMS -> R.string.err_no_albums
        SyncError.NET_UNREACHABLE -> R.string.err_net_unreachable
        SyncError.NET_DENIED -> R.string.err_net_denied
        SyncError.NET_MISSING -> R.string.err_net_missing
        SyncError.UNKNOWN, null -> R.string.err_unknown
    },
)

/** A cover, in the shape of a printed photo. */
class CoverImage(context: Context) : ImageView(context) {
    override fun onMeasure(w: Int, h: Int) {
        val side = MeasureSpec.getSize(w)
        setMeasuredDimension(side, side * 3 / 4)
    }
}

/** A frame that keeps the shape of its picture when it has to be lower. */
class PictureFrame(context: Context) : FrameLayout(context) {
    private var highest = Int.MAX_VALUE

    fun limit(height: Int) {
        if (height == highest) return
        highest = height
        var v: View? = this
        while (v != null) { v.forceLayout(); v = v.parent as? View }
    }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        if (measuredHeight <= highest) return
        super.onMeasure(MeasureSpec.makeMeasureSpec((measuredWidth.toLong() * highest / measuredHeight).toInt(), MeasureSpec.EXACTLY), h)
    }
}
