package io.github.yayaya142.photoframe.ui

import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.yayaya142.photoframe.BuildConfig
import io.github.yayaya142.photoframe.R
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.Border
import io.github.yayaya142.photoframe.data.ClockFont
import io.github.yayaya142.photoframe.data.ClockPlace
import io.github.yayaya142.photoframe.data.ClockSize
import io.github.yayaya142.photoframe.data.FitMode
import io.github.yayaya142.photoframe.data.Look
import io.github.yayaya142.photoframe.data.Motion
import io.github.yayaya142.photoframe.data.MotionStrength
import io.github.yayaya142.photoframe.data.NightMode
import io.github.yayaya142.photoframe.data.Order
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.data.Tone
import io.github.yayaya142.photoframe.data.Transition
import io.github.yayaya142.photoframe.show.MiniScreen
import io.github.yayaya142.photoframe.show.SlideshowActivity
import io.github.yayaya142.photoframe.sync.SyncState
import io.github.yayaya142.photoframe.sync.SyncWorker
import io.github.yayaya142.photoframe.system.Kiosk
import io.github.yayaya142.photoframe.update.UpdateState
import java.text.NumberFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A small slideshow at the side plays with the settings as they are, and every option is a picture
 * of what it does. Everything is saved the moment it is touched.
 */
class SettingsActivity : ComponentActivity() {
    private lateinit var kit: Kit
    private lateinit var previews: Previews
    private val prefs by lazy { app.prefs }
    private val live = ArrayList<() -> Unit>()
    private var samples: Samples? = null
    private var heroRound = 0

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (prefs.source == null) { // Opened from Android's screen saver settings before the first setup.
            startActivity(Intent(this, SetupActivity::class.java)); finish(); return
        }
        build()
        lifecycleScope.launch {
            if (app.ambience == null) {
                val photo = withContext(Dispatchers.IO) { app.repo.all().filter { it.ready }.randomOrNull() }
                val found = photo?.let { withContext(Dispatchers.IO) { Ambience.of(this@SettingsActivity, it) } }
                if (found != null) { app.ambience = found; build() }
            }
            loadSamples()
        }
        // One slow heartbeat keeps the counters right; cheaper and simpler than observing each.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { while (true) { refresh(); delay(700) } }
                while (true) previews.step()
            }
        }
        lifecycleScope.launch { app.updater.check(quiet = true) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (prefs.source == null || kit.wide == (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)) return
        val scroll = findViewById<View>(R.id.page_scroll).scrollY
        samples = null
        build()
        findViewById<View>(R.id.page_scroll).let { it.post { it.scrollTo(0, scroll) } }
        lifecycleScope.launch { loadSamples() }
    }

    private suspend fun loadSamples() {
        val found = Samples.load(this, app.ambience?.photoId)
        samples = found
        previews.fill(found)
    }

    private fun build() {
        kit = Kit(this, app.ambience ?: Ambience.default)
        previews = Previews(this)
        live.clear()
        setContentView(kit.page(pane(), kit.column(slideshow(), effects(), info(), night(), storage(), device(), about()).apply {
            // The first section needs no line above it.
            (getChildAt(0) as ViewGroup).getChildAt(0).visibility = View.GONE
            (getChildAt(0) as ViewGroup).getChildAt(1).setPadding(0, 0, 0, kit.dp(6))
        }, maxWidth = 760))
        refresh()
        samples?.let(previews::fill)
    }

    /** After a choice, every preview shows it at once. */
    private fun changed() = previews.refresh()

    private fun backToSlideshow() {
        startActivity(Intent(this, SlideshowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    // ---- The frame at the side ----

    private lateinit var hero: MiniScreen

    private fun pane(): View {
        hero = previews.moving(kit.dp(4).toFloat(), { prefs.look }) { screen, s, _ -> playHero(screen, s) }
        val frame = kit.framed(hero)
        val source = sourceInfo()
        val title = kit.heading(getString(R.string.settings), 34f)
        val play = kit.button(getString(R.string.play_now)) { backToSlideshow() }
        return if (kit.wide) kit.column(title, frame, source, play) {
            clipChildren = false; clipToPadding = false
            frame.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(18); bottomMargin = kit.dp(22) }
            play.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(12) }
        } else kit.row {
            clipChildren = false; clipToPadding = false
            addView(frame, LinearLayout.LayoutParams(kit.uprightFrame(230), -2))
            addView(kit.column(title, source, play) {
                source.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(18) }
                play.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(12) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(28) })
        }
    }

    /** By turns a photo that fits the screen and one that does not, which is where the choices differ. */
    private fun playHero(screen: MiniScreen, s: Samples) {
        val n = heroRound++
        val style = tried ?: prefs.transitions.toList().let { it[n % it.size] }
        tried = null
        screen.slides.motion = prefs.motion
        screen.slides.motions = triedMotion?.let(::setOf) ?: prefs.motions
        triedMotion = null
        screen.slides.strength = prefs.motionStrength
        screen.slides.border = prefs.border
        screen.slides.tone = prefs.tone
        screen.slides.slideMs = Previews.PACE_MS + prefs.transitionMs
        screen.show(if (n % 2 == 0) s.full(n / 2) else s.odd(prefs.fit, n / 2), style, if (style == Transition.NONE) 0 else prefs.transitionMs.toLong())
    }

    /** What was just touched is shown next, even when others are chosen as well. */
    private var tried: Transition? = null
    private var triedMotion: Motion? = null

    private fun showNow(odd: Boolean? = null) {
        if (odd != null && (heroRound % 2 == 1) != odd) heroRound++
        samples?.let { playHero(hero, it) }
    }

    // ---- Photos ----

    private fun sourceInfo(): View {
        val source = prefs.source!!
        val title = kit.heading("", 24f)
        val counts = kit.detail()
        val status = kit.detail()
        val meter = Meter(kit)
        val picked = source.type == SourceType.PICKED
        val syncButton = kit.button(getString(if (picked) R.string.picked_add else R.string.sync_now), primary = false) {
            if (picked) startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.ADD, true))
            else { app.sync.request(byUser = true); refresh() }
        }
        live += {
            val now = prefs.source ?: source
            title.update(now.title.ifEmpty {
                getString(when (now.type) {
                    SourceType.GOOGLE -> R.string.google_title
                    SourceType.FOLDER -> R.string.folder
                    SourceType.ACCOUNT -> R.string.picked_title
                    SourceType.PICKED -> R.string.picked_source
                    else -> R.string.all_photos
                })
            })
            val s = app.repo.stats()
            counts.update(when (now.type) {
                SourceType.GOOGLE, SourceType.ACCOUNT, SourceType.NETWORK -> getString(R.string.photos_saved, s.ready, s.total, size(s.bytes))
                SourceType.PICKED -> resources.getQuantityString(R.plurals.photos_size, s.total, s.total, size(s.bytes))
                else -> resources.getQuantityString(R.plurals.photos_count, s.total, s.total)
            })
            meter.value = if (s.total == 0) 0f else s.ready.toFloat() / s.total
            // Only of interest while photos are missing.
            meter.visibility = if (now.type.synced && s.ready < s.total) View.VISIBLE else View.GONE
            val state = app.sync.state.value
            syncButton.isEnabled = state is SyncState.Idle
            syncButton.alpha = if (syncButton.isEnabled) 1f else .5f
            val error = prefs.lastSyncError
            status.setTextColor(kit.color(if (error.isNotEmpty() && state is SyncState.Idle) R.color.danger else R.color.muted))
            status.update(when (state) {
                is SyncState.Listing -> getString(R.string.syncing_list, state.found)
                is SyncState.Downloading -> getString(R.string.syncing_download, state.done, state.total)
                SyncState.Idle -> listOfNotNull(message(this, error).takeIf { error.isNotEmpty() }, if (picked) getString(R.string.picked_stored) else lastSync()).joinToString("\n")
            })
        }
        return kit.column(
            title,
            counts.apply { setPadding(0, kit.dp(6), 0, 0) },
            meter.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) } },
            status.apply { setPadding(0, kit.dp(4), 0, 0) },
            kit.row {
                val change = kit.button(getString(R.string.change_source), primary = false) { startActivity(Intent(context, SetupActivity::class.java)) }
                addView(change, LinearLayout.LayoutParams(0, -2, 1f))
                addView(syncButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(10) })
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(18) }
            },
        ).apply {
            if (source.type == SourceType.ACCOUNT) addView(
                kit.button(getString(R.string.account_manage), primary = false) { startActivity(Intent(context, SetupActivity::class.java).putExtra(SetupActivity.ACCOUNT, true)) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) },
            )
        }
    }

    private fun lastSync(): String = if (prefs.lastSyncOk == 0L) getString(R.string.never_synced) else getString(
        R.string.last_sync,
        DateUtils.formatDateTime(this, prefs.lastSyncOk, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
    )

    // ---- Slideshow ----

    private val radius get() = kit.dp(10).toFloat()

    private fun slideshow() = kit.section(
        getString(R.string.section_slideshow),
        kit.gallery(
            getString(R.string.fit),
            listOf(FitMode.PAIR to getString(R.string.fit_pair), FitMode.BLUR to getString(R.string.fit_blur), FitMode.FILL to getString(R.string.fit_fill)),
            prefs.fit, columns = 3,
            describe = { getString(when (it) { FitMode.PAIR -> R.string.fit_pair_text; FitMode.BLUR -> R.string.fit_blur_text; FitMode.FILL -> R.string.fit_fill_text }) },
            thumb = { fit -> previews.still(radius, ::Look) { it.odd(fit) } },
        ) { prefs.fit = it; showNow(odd = true) },
        kit.gallery(
            getString(R.string.border),
            listOf(Border.NONE to getString(R.string.border_none), Border.ROUNDED to getString(R.string.border_rounded), Border.MAT to getString(R.string.border_mat)),
            prefs.border, columns = 3,
            thumb = { border -> previews.still(radius, ::Look) { it.odd(prefs.fit) }.apply { slides.border = border } },
        ) { prefs.border = it; showNow() },
        kit.gallery(
            getString(R.string.tone),
            listOf(Tone.NATURAL to R.string.tone_natural, Tone.WARM to R.string.tone_warm, Tone.SOFT to R.string.tone_soft, Tone.SEPIA to R.string.tone_sepia, Tone.BLACK_WHITE to R.string.tone_bw).map { it.first to getString(it.second) },
            prefs.tone, columns = 5,
            thumb = { tone -> previews.still(radius, ::Look) { it.full(0) }.apply { slides.tone = tone } },
        ) { prefs.tone = it; showNow() },
        kit.steps(
            getString(R.string.interval),
            listOf(5, 10, 15, 30, 60, 300, 900, 1800).map { Kit.Stop(it, if (it < 60) getString(R.string.seconds, it) else getString(R.string.minutes, it / 60), spoken = duration(it)) },
            prefs.intervalSec, { getString(R.string.per_hour, duration(it), 3600 / it) },
        ) { prefs.intervalSec = it },
        order(),
    )

    private fun order(): View {
        val names = prefs.sourceType == SourceType.NETWORK
        val often = kit.column(
            kit.toggle(getString(R.string.on_this_day), getString(R.string.on_this_day_text), prefs.onThisDay) { prefs.onThisDay = it },
            kit.toggle(getString(R.string.favorites_often), getString(R.string.favorites_text), prefs.favoritesOften) { prefs.favoritesOften = it },
        )
        fun show() { often.visibility = if (prefs.order == Order.SHUFFLE || prefs.order == Order.NEW_OFTEN) View.VISIBLE else View.GONE }
        show()
        return kit.column(
            kit.choices(
                getString(R.string.order),
                listOfNotNull(
                    Kit.Choice(Order.SHUFFLE, getString(R.string.order_shuffle), getString(R.string.order_shuffle_text)),
                    Kit.Choice(Order.NEW_OFTEN, getString(R.string.order_new), getString(R.string.order_new_text)),
                    Kit.Choice(Order.NEWEST, getString(R.string.order_newest), getString(R.string.order_newest_text)),
                    Kit.Choice(Order.OLDEST, getString(R.string.order_oldest), getString(R.string.order_oldest_text)),
                    if (names) Kit.Choice(Order.NAME, getString(R.string.order_name), getString(R.string.order_name_text)) else null,
                ),
                prefs.order,
            ) { if (prefs.order != it) { prefs.order = it; app.repo.restartRound(); show() } },
            often,
        )
    }

    // ---- Transitions and motion ----

    private fun effects(): View {
        val moving = kit.column(
            kit.manyOf(
                getString(R.string.motions),
                listOf(
                    Motion.ZOOM_IN to R.string.mo_in, Motion.ZOOM_OUT to R.string.mo_out, Motion.SIDE to R.string.mo_side, Motion.RISE to R.string.mo_rise,
                    Motion.DIAGONAL to R.string.mo_diagonal, Motion.BREATHE to R.string.mo_breathe, Motion.FLOAT to R.string.mo_float,
                ).map { it.first to getString(it.second) },
                prefs.motions, columns = 4,
                describe = { resources.getQuantityString(R.plurals.take_turns, it, it) },
                thumb = { motion ->
                    previews.moving(radius, ::Look) { screen, s, n ->
                        screen.slides.motion = true
                        screen.slides.motions = setOf(motion)
                        // In three seconds and this small, only a clear movement can be told from the others.
                        screen.slides.strength = MotionStrength.LIVELY
                        screen.slides.slideMs = Previews.PACE_MS
                        screen.show(s.full(n / 2), if (n % 2 == 0) Transition.FADE else Transition.NONE, 500)
                    }
                },
            ) { now, touched -> prefs.motions = now; triedMotion = touched?.takeIf { it in now }; showNow(odd = false) },
            kit.steps(
                getString(R.string.strength),
                listOf(MotionStrength.SUBTLE to R.string.strength_subtle, MotionStrength.GENTLE to R.string.strength_gentle, MotionStrength.LIVELY to R.string.strength_lively).map { Kit.Stop(it.first, getString(it.second)) },
                prefs.motionStrength, { getString(R.string.strength_text) },
            ) { prefs.motionStrength = it; showNow(odd = false) },
        )
        fun show() { moving.visibility = if (prefs.motion) View.VISIBLE else View.GONE }
        show()
        return kit.section(
            getString(R.string.section_effects),
            kit.manyOf(
                getString(R.string.transition),
                listOf(
                    Transition.FADE to R.string.tr_fade, Transition.SLIDE to R.string.tr_slide, Transition.PUSH to R.string.tr_push, Transition.RISE to R.string.tr_rise,
                    Transition.ZOOM to R.string.tr_zoom, Transition.WIPE to R.string.tr_wipe, Transition.CIRCLE to R.string.tr_circle, Transition.DOORS to R.string.tr_doors,
                    Transition.BLINDS to R.string.tr_blinds, Transition.FLIP to R.string.tr_flip, Transition.BLACK to R.string.tr_black, Transition.NONE to R.string.tr_none,
                ).map { it.first to getString(it.second) },
                prefs.transitions, columns = 4, alone = Transition.NONE,
                describe = { if (it == 0) getString(R.string.transition_none) else resources.getQuantityString(R.plurals.take_turns, it, it) },
                thumb = { transition ->
                    previews.moving(radius, ::Look) { screen, s, n -> screen.show(s.full(n), transition, if (transition == Transition.NONE) 0 else prefs.transitionMs.toLong()) }
                },
            ) { now, touched -> prefs.transitions = now; tried = touched?.takeIf { it in now }; showNow() },
            kit.steps(
                getString(R.string.speed),
                listOf(800 to R.string.speed_quick, 1400 to R.string.speed_normal, 2500 to R.string.speed_slow).map { Kit.Stop(it.first, getString(it.second)) },
                prefs.transitionMs, { getString(R.string.speed_text, it / 1000f) },
            ) { prefs.transitionMs = it; showNow() },
            kit.toggle(getString(R.string.motion), getString(R.string.motion_text), prefs.motion) { prefs.motion = it; show(); showNow() },
            moving,
        )
    }

    private fun duration(seconds: Int) = if (seconds < 60) getString(R.string.seconds_long, seconds) else resources.getQuantityString(R.plurals.minutes_long, seconds / 60, seconds / 60)

    // ---- Clock and details ----

    /** Clock and date as they are set, with one thing changed. */
    private fun clockLook(change: Look.() -> Look): () -> Look = { prefs.look.copy(clock = true, photoDate = false, place = false, folder = false).change() }

    private fun info() = kit.section(
        getString(R.string.section_info),
        kit.gallery(
            getString(R.string.clock_font),
            listOf(ClockFont.THIN to getString(R.string.font_thin), ClockFont.CLASSIC to getString(R.string.font_classic), ClockFont.BOLD to getString(R.string.font_bold)),
            prefs.clockFont, columns = 3,
            thumb = { font -> previews.still(radius, clockLook { copy(font = font, size = ClockSize.LARGE) }) { it.full(0) } },
        ) { prefs.clockFont = it; changed() },
        kit.gallery(
            getString(R.string.clock_size),
            listOf(ClockSize.SMALL to getString(R.string.size_small), ClockSize.MEDIUM to getString(R.string.size_medium), ClockSize.LARGE to getString(R.string.size_large)),
            prefs.clockSize, columns = 3,
            thumb = { size -> previews.still(radius, clockLook { copy(size = size) }) { it.full(1) } },
        ) { prefs.clockSize = it; changed() },
        kit.gallery(
            getString(R.string.clock_place),
            listOf(
                ClockPlace.TOP_START to R.string.place_tl, ClockPlace.TOP_END to R.string.place_tr,
                ClockPlace.BOTTOM_START to R.string.place_bl, ClockPlace.BOTTOM_END to R.string.place_br,
            ).map { it.first to getString(it.second) },
            prefs.clockPlace, columns = 4,
            thumb = { corner -> previews.still(radius, clockLook { copy(corner = corner) }) { it.full(0) } },
        ) { prefs.clockPlace = it; changed() },
        kit.toggle(getString(R.string.clock_wanders), getString(R.string.clock_wanders_text), prefs.clockWanders) { prefs.clockWanders = it; changed() },
        kit.toggle(getString(R.string.show_clock), null, prefs.showClock) { prefs.showClock = it; changed() },
        kit.toggle(getString(R.string.show_date), null, prefs.showDate) { prefs.showDate = it; changed() },
        kit.toggle(getString(R.string.show_photo_date), null, prefs.showPhotoDate) { prefs.showPhotoDate = it; changed() },
        kit.toggle(getString(R.string.show_place), getString(R.string.show_place_text), prefs.showPlace) { prefs.showPlace = it; changed() },
    ).apply {
        if (prefs.sourceType == SourceType.NETWORK) addView(kit.toggle(getString(R.string.show_folder), getString(R.string.show_folder_text), prefs.showFolder) { prefs.showFolder = it; changed() })
    }

    // ---- Night ----

    private fun night(): View {
        val bar = NightBar(kit, { prefs.nightStartMin }, { prefs.nightEndMin })
        val times = kit.column(
            bar.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10); bottomMargin = kit.dp(6) } },
            time(R.string.night_from, { prefs.nightStartMin }) { prefs.nightStartMin = it; bar.invalidate() },
            time(R.string.night_to, { prefs.nightEndMin }) { prefs.nightEndMin = it; bar.invalidate() },
        )
        fun showTimes() { times.visibility = if (prefs.nightMode == NightMode.OFF) View.GONE else View.VISIBLE }
        showTimes()
        return kit.section(
            getString(R.string.section_night),
            kit.gallery(
                getString(R.string.night_mode),
                listOf(NightMode.OFF to R.string.night_off, NightMode.DIM to R.string.night_dim, NightMode.CLOCK to R.string.night_clock, NightMode.BLACK to R.string.night_black)
                    .map { it.first to getString(it.second) },
                prefs.nightMode, columns = 4,
                describe = { if (it == NightMode.CLOCK || it == NightMode.BLACK) getString(R.string.night_text) else "" },
                thumb = { mode ->
                    val look: () -> Look = if (mode == NightMode.BLACK) ::Look else { { prefs.look.copy(photoDate = false, place = false, folder = false) } }
                    previews.still(radius, look) { it.full(1) }.apply {
                        overlay.nightClock = mode == NightMode.CLOCK
                        // The preview cannot turn the screen down, so it shows darker photos instead.
                        dim(when (mode) { NightMode.OFF -> 0f; NightMode.DIM -> .72f; else -> 1f })
                    }
                },
            ) { prefs.nightMode = it; showTimes() },
            times,
        )
    }

    private fun time(title: Int, get: () -> Int, set: (Int) -> Unit): View {
        val h24 = DateFormat.is24HourFormat(this)
        val value = kit.heading("", 24f).apply { setTextColor(kit.color(R.color.accent)) }
        fun paint() { value.text = LocalTime.of(get() / 60, get() % 60).format(DateTimeFormatter.ofPattern(if (h24) "H:mm" else "h:mm a", Lang.of(this))) }
        paint()
        return kit.item(getString(title), end = value) {
            TimePickerDialog(this, { _, h, m -> set(h * 60 + m); paint() }, get() / 60, get() % 60, h24).show()
        }
    }

    // ---- Storage ----

    private fun storage(): View {
        val check = kit.steps(
            getString(R.string.check_every),
            listOf(60 to R.string.check_hour, 360 to R.string.check_quarter, 1440 to R.string.check_day, 0 to R.string.check_never).map { Kit.Stop(it.first, getString(it.second)) },
            prefs.checkEvery, { getString(if (it == 0) R.string.check_never_text else R.string.check_text) },
        ) { prefs.checkEvery = it; SyncWorker.schedule(applicationContext) }
        val hidden = kit.item(getString(R.string.hidden_photos, 0), end = kit.button(getString(R.string.show_again), primary = false) { app.repo.unhideAll(); refresh() })
        live += {
            val count = app.repo.stats().hidden
            hidden.visibility = if (count == 0) View.GONE else View.VISIBLE
            ((hidden.getChildAt(0) as LinearLayout).getChildAt(0) as TextView).update(getString(R.string.hidden_photos, count))
        }
        val free = size(StatFs(filesDir.path).availableBytes)
        val stats = app.repo.stats()
        val each = if (stats.ready > 0 && stats.bytes > 0) stats.bytes / stats.ready else 600_000L
        val limit = kit.steps(
            getString(R.string.cache_limit),
            listOf(500, 1024, 2048, 5120, 10240, 20480).map {
                val room = (it * 1024L * 1024 / each).let { n -> if (n > 1000) n / 100 * 100 else n / 10 * 10 }
                Kit.Stop(it, if (it < 1024) "$it MB" else "${it / 1024} GB", getString(R.string.about_photos, NumberFormat.getIntegerInstance(Lang.of(this)).format(room)))
            },
            prefs.cacheMb, { getString(R.string.cache_text) + "\n" + getString(R.string.free_space, free) },
        ) { prefs.cacheMb = it; app.sync.requestTopUp() }
        if (!prefs.sourceType.synced) { limit.visibility = View.GONE; check.visibility = View.GONE }
        return kit.section(getString(R.string.section_storage), check, limit, hidden).also { section ->
            // For device albums only the hidden photos are left here, and often there are none.
            live += { section.visibility = if (limit.visibility == View.GONE && hidden.visibility == View.GONE) View.GONE else View.VISIBLE }
        }
    }

    // ---- Tablet ----

    private fun device(): View {
        val bootDetail = kit.text(getString(R.string.boot_missing), 14f, R.color.danger).apply { setPadding(0, 0, 0, kit.dp(12)) }
        bootDetail.setOnClickListener { askOverlay() }
        live += { bootDetail.visibility = if (prefs.startOnBoot && !Settings.canDrawOverlays(this)) View.VISIBLE else View.GONE }
        val boot = kit.column(
            kit.toggle(getString(R.string.start_on_boot), getString(R.string.boot_text), prefs.startOnBoot) {
                prefs.startOnBoot = it
                if (it && !Settings.canDrawOverlays(this)) askOverlay()
                refresh()
            },
            bootDetail,
        )
        fun show() { boot.visibility = if (Kiosk.isInCharge(this)) View.GONE else View.VISIBLE }
        show()
        return kit.section(
            getString(R.string.section_device),
            kit.toggle(getString(R.string.kiosk), getString(R.string.kiosk_text), prefs.kiosk) { prefs.kiosk = it; show() }.apply { if (!Kiosk.isInstalled(context)) visibility = View.GONE },
            boot,
            kit.item(getString(R.string.screensaver), kit.detail(getString(R.string.screensaver_text))) { open(Intent(Settings.ACTION_DREAM_SETTINGS)) },
        )
    }

    private fun askOverlay() = open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))

    // ---- About and updates ----

    private fun about(): View {
        val status = kit.detail()
        val button = kit.button("", primary = false) {
            when (val s = app.updater.state.value) {
                is UpdateState.Available ->
                    if (packageManager.canRequestPackageInstalls()) app.scope.launch { app.updater.install(s.release) }
                    else { toast(R.string.upd_allow); open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                else -> lifecycleScope.launch { app.updater.check() }
            }
        }
        live += {
            val s = app.updater.state.value
            val working = s == UpdateState.Checking || s is UpdateState.Downloading || s == UpdateState.Installing
            button.isEnabled = !working
            button.alpha = if (working) .5f else 1f
            button.update(getString(if (s is UpdateState.Available) R.string.upd_install else R.string.check_updates))
            status.visibility = if (s == UpdateState.Idle) View.GONE else View.VISIBLE
            status.setTextColor(kit.color(if (s is UpdateState.Failed) R.color.danger else if (s is UpdateState.Available) R.color.accent else R.color.muted))
            status.update(when (s) {
                UpdateState.Idle -> ""
                UpdateState.Checking -> getString(R.string.upd_checking)
                UpdateState.Latest -> getString(R.string.upd_latest)
                is UpdateState.Available -> getString(R.string.upd_available, s.release.version)
                is UpdateState.Downloading -> getString(R.string.upd_downloading, s.percent)
                UpdateState.Installing -> getString(R.string.upd_installing)
                UpdateState.Failed.NETWORK -> getString(R.string.upd_failed_network)
                UpdateState.Failed.VERIFY -> getString(R.string.upd_failed_verify)
                UpdateState.Failed.INSTALL -> getString(R.string.upd_failed_install)
            })
        }
        return kit.column(
            kit.section(getString(R.string.section_about), kit.item(getString(R.string.version, BuildConfig.VERSION_NAME), status, button)),
            kit.detail(getString(R.string.credits)).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; setPadding(0, kit.dp(20), 0, 0) },
        )
    }

    /** Setting equal text would still wake up screen readers and the layout. */
    private fun TextView.update(value: String) { if (text.toString() != value) text = value }
    private fun refresh() = live.forEach { it() }
    private fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)
    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun open(intent: Intent) = try { startActivity(intent) } catch (_: ActivityNotFoundException) { toast(R.string.not_available) }
}
