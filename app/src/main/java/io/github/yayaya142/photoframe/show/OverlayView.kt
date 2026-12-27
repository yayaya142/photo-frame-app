package io.github.yayaya142.photoframe.show

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.yayaya142.photoframe.R
import io.github.yayaya142.photoframe.data.ClockFont
import io.github.yayaya142.photoframe.data.ClockPlace
import io.github.yayaya142.photoframe.data.ClockSize
import io.github.yayaya142.photoframe.data.Look
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.ui.Lang
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Clock, date and photo details. Readable on any photo, and never still for long. */
class OverlayView(context: Context) : FrameLayout(context) {
    private val locale = Lang.of(context)
    private val density = resources.displayMetrics.density
    private val topShade = shade(GradientDrawable.Orientation.TOP_BOTTOM)
    private val bottomShade = shade(GradientDrawable.Orientation.BOTTOM_TOP)
    private val time = text("sans-serif-light")
    private val date = text("sans-serif")
    private val clockBox = column(time, date)
    private val taken = text("sans-serif-medium")
    private val place = text("sans-serif")
    private val infoBox = column(taken, place)
    /** The words without their shades: a shade that breathes would look like a flickering screen. */
    private val words = FrameLayout(context)
    private var clockAtTop = false
    private var placed = ClockPlace.BOTTOM_START
    /** What is written now. During a breath [next] already holds what follows. */
    private var photos: List<Photo> = emptyList()
    private var next: List<Photo> = emptyList()
    private var breathing = false
    private var moving = false
    private var driftTo = 0f to 0f

    /** On the real screen it breathes and glides; the small previews hold still. */
    var live = false
    /** Goes to another corner every hour. */
    var wanders = false
    private var look = Look()

    /** Only a faint clock, for the night. */
    var nightClock = false
        set(value) { field = value; refresh() }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(topShade); addView(bottomShade); addView(words, LayoutParams(-1, -1))
        words.addView(clockBox); words.addView(infoBox)
    }

    fun apply(look: Look) {
        this.look = look
        time.typeface = when (look.font) {
            ClockFont.THIN -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            ClockFont.CLASSIC -> resources.getFont(R.font.marcellus)
            ClockFont.BOLD -> Typeface.create("sans-serif-black", Typeface.NORMAL)
        }
        date.typeface = if (look.font == ClockFont.CLASSIC) time.typeface else Typeface.create("sans-serif", Typeface.NORMAL)
        layoutText(); refresh()
    }

    fun setPhotos(photos: List<Photo>) {
        next = photos
        if (breathing) return
        val sameOnes = photos.map { it.id } == this.photos.map { it.id }
        if (!live || width == 0 || photos.isEmpty() || sameOnes) { settle(); return }
        breathing = true
        words.animate().alpha(.2f).scaleX(.985f).scaleY(.985f).setDuration(700).withEndAction {
            breathing = false
            settle()
            words.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1100)
        }
    }

    private fun settle() { photos = next; refresh() }

    /** Fades out, and comes back in the corner of this hour. */
    private fun move() {
        moving = true
        animate().alpha(0f).setDuration(1200).withEndAction {
            layoutText()
            drift(ZonedDateTime.now(), glide = false)
            moving = false
            refresh()
            animate().alpha(1f).setDuration(1600)
        }
    }

    private fun corner(now: ZonedDateTime) =
        if (wanders) cornerAt(look.corner, now.toLocalDate().toEpochDay() + now.hour) else look.corner

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { layoutText(); refresh() }
    }

    private fun layoutText() {
        if (width == 0) return
        val base = min(width, height).toFloat()
        val clock = base * when (look.size) { ClockSize.SMALL -> .10f; ClockSize.MEDIUM -> .15f; ClockSize.LARGE -> .23f }
        val small = (base * .030f).coerceIn(14 * density, 30 * density)
        time.setTextSize(0, clock)
        date.setTextSize(0, (clock * .24f).coerceAtLeast(small))
        taken.setTextSize(0, small)
        place.setTextSize(0, small * .88f)
        shadow(time, clock * .05f); shadow(date, small * .25f); shadow(taken, small * .25f); shadow(place, small * .25f)

        val place = corner(ZonedDateTime.now())
        placed = place
        clockAtTop = place == ClockPlace.TOP_START || place == ClockPlace.TOP_END
        val clockEnd = place == ClockPlace.BOTTOM_END || place == ClockPlace.TOP_END
        val margin = (base * .05f).toInt()
        put(clockBox, if (clockAtTop) Gravity.TOP else Gravity.BOTTOM, clockEnd, margin)
        // The details take the other bottom corner, so the two never meet.
        put(infoBox, Gravity.BOTTOM, if (clockAtTop) clockEnd else !clockEnd, margin)
        topShade.layoutParams = LayoutParams(-1, (height * .34f).toInt(), Gravity.TOP)
        bottomShade.layoutParams = LayoutParams(-1, (height * .34f).toInt(), Gravity.BOTTOM)
        infoBox.maxWidth((width * .5f).toInt())
    }

    private fun LinearLayout.maxWidth(px: Int) { taken.maxWidth = px; place.maxWidth = px }

    private fun put(box: LinearLayout, vertical: Int, end: Boolean, margin: Int) {
        val side = if (end) Gravity.END else Gravity.START
        box.gravity = side
        for (i in 0 until box.childCount) (box.getChildAt(i) as TextView).gravity = side
        box.layoutParams = LayoutParams(-2, -2, vertical or side).apply { setMargins(margin, margin, margin, margin) }
    }

    /** Called every minute at least, and with every photo. */
    fun refresh() {
        val now = ZonedDateTime.now()
        val pattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        // On an upright screen the two photos are one above the other, and so are their dates.
        val separator = if (height > width) "\n" else "  ·  "
        set(time, if (look.clock || nightClock) now.format(DateTimeFormatter.ofPattern(pattern, locale)) else "")
        set(date, if (look.date || nightClock) now.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale)) else "")
        set(taken, if (look.photoDate && !nightClock) photos.mapNotNull { dateOf(it, now.toLocalDate()) }.distinct().joinToString(separator) else "")
        set(place, if (nightClock) "" else photos.mapNotNull { p ->
            listOfNotNull(p.folder.takeIf { look.folder }, p.place.takeIf { look.place }).filter { it.isNotEmpty() }.joinToString("  ·  ").ifEmpty { null }
        }.distinct().joinToString(separator))
        val clockOn = time.visibility == View.VISIBLE || date.visibility == View.VISIBLE
        val infoOn = taken.visibility == View.VISIBLE || place.visibility == View.VISIBLE
        topShade.visibility = if (clockOn && clockAtTop && !nightClock) VISIBLE else GONE
        bottomShade.visibility = if (!nightClock && (infoOn || clockOn && !clockAtTop)) VISIBLE else GONE
        clockBox.alpha = if (nightClock) .45f else 1f
        drift(now, glide = live)
        if (live && width > 0 && !moving && corner(now) != placed) move()
    }

    /** Walks slowly around a small circle, so no pixel shows the same white line all day. */
    private fun drift(now: ZonedDateTime, glide: Boolean) {
        val minute = now.toEpochSecond() / 60
        val reach = min(width, height) * (if (nightClock) .10f else .018f)
        val angle = minute * 0.7
        val x = (cos(angle) * reach).toFloat()
        val y = (sin(angle * 1.3) * reach).toFloat()
        if (glide && driftTo == x to y) return
        driftTo = x to y
        for (box in listOf(clockBox, infoBox)) {
            val toX = if (nightClock) x + (if (box.layoutDirectionIsEnd()) -reach else reach) else x
            val toY = if (nightClock) y + (if (clockAtTop) reach else -reach) else y
            if (glide) box.animate().translationX(toX).translationY(toY).setDuration(2500)
            else { box.animate().cancel(); box.translationX = toX; box.translationY = toY }
        }
    }

    private fun View.layoutDirectionIsEnd(): Boolean {
        val end = (layoutParams as LayoutParams).gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK == Gravity.END
        return end != (this@OverlayView.layoutDirection == LAYOUT_DIRECTION_RTL)
    }

    private fun dateOf(photo: Photo, today: LocalDate): String? {
        if (photo.takenAt == 0L) return null
        val zone: ZoneId = photo.tzOffsetMs?.let { ZoneOffset.ofTotalSeconds(it / 1000) } ?: ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(photo.takenAt).atZone(zone).toLocalDate()
        val text = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
        val years = today.year - day.year
        if (years < 1 || day.month != today.month || day.dayOfMonth != today.dayOfMonth) return text
        return if (years == 1) context.getString(R.string.years_ago_one) else context.getString(R.string.years_ago_many, years)
    }

    private fun set(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
        view.visibility = if (text.isEmpty()) GONE else VISIBLE
    }

    private fun shadow(view: TextView, radius: Float) = view.setShadowLayer(radius.coerceIn(2f, 24f), 0f, radius * .3f, 0xB0000000.toInt())

    private fun text(font: String) = TextView(context).apply {
        typeface = Typeface.create(font, Typeface.NORMAL)
        setTextColor(Color.WHITE)
        includeFontPadding = false
        fontFeatureSettings = "tnum"
    }

    private fun column(vararg children: TextView) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipToPadding = false; clipChildren = false
        children.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) topMargin = (6 * density).toInt() })
        }
    }

    private fun shade(direction: GradientDrawable.Orientation) = View(context).apply {
        background = GradientDrawable(direction, intArrayOf(0x99000000.toInt(), 0x47000000, 0))
    }

    companion object {
        /** One corner after the other, so each gets the same share of the day. */
        internal fun cornerAt(home: ClockPlace, hour: Long): ClockPlace {
            val corners = listOf(ClockPlace.BOTTOM_START, ClockPlace.BOTTOM_END, ClockPlace.TOP_START, ClockPlace.TOP_END)
            return corners[Math.floorMod(corners.indexOf(home).coerceAtLeast(0) + hour, 4L).toInt()]
        }
    }
}
