package io.github.yayaya142.photoframe.ui

import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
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
import io.github.yayaya142.photoframe.data.ClockPlace
import io.github.yayaya142.photoframe.data.ClockSize
import io.github.yayaya142.photoframe.data.FitMode
import io.github.yayaya142.photoframe.data.NightMode
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.data.Transition
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.show.SlideshowActivity
import io.github.yayaya142.photoframe.sync.SyncState
import io.github.yayaya142.photoframe.update.UpdateState
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One page, every choice visible, everything saved the moment it is touched. */
class SettingsActivity : ComponentActivity() {
    private lateinit var kit: Kit
    private val prefs by lazy { app.prefs }
    private val live = ArrayList<() -> Unit>()

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (prefs.source == null) { // Opened from Android's screen saver settings before the first setup.
            startActivity(Intent(this, SetupActivity::class.java)); finish(); return
        }
        kit = Kit(this)
        setContentView(kit.page(content()))
        // One slow heartbeat keeps the counters right; cheaper and simpler than observing each.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { live.forEach { it() }; delay(700) } }
        }
        lifecycleScope.launch { app.updater.check(quiet = true) }
    }

    private fun content() = kit.column(
        kit.row {
            addView(kit.text(getString(R.string.settings), 30f, bold = true).apply { isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(kit.button(getString(R.string.play_now)) { backToSlideshow() })
            setPaddingRelative(kit.dp(4), 0, 0, 0)
        },
        kit.section(getString(R.string.section_source), sourceCard()),
        slideshow(), info(), storage(), night(), device(), about(),
    )

    private fun backToSlideshow() {
        startActivity(Intent(this, SlideshowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    // ---- Photos ----

    private fun sourceCard(): View {
        val source = prefs.source!!
        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = kit.shape(kit.color(R.color.field), 14); clipToOutline = true
        }
        val title = kit.text("", 20f, bold = true)
        val counts = kit.detail()
        val status = kit.detail()
        val syncButton = kit.button(getString(R.string.sync_now), primary = false) { app.sync.request(byUser = true); refresh() }
        live += {
            val now = prefs.source ?: source
            title.update(now.title.ifEmpty {
                getString(if (now.type == SourceType.GOOGLE) R.string.google_title else if (now.type == SourceType.FOLDER) R.string.folder else R.string.all_photos)
            })
            val s = app.repo.stats()
            counts.update(if (now.type == SourceType.GOOGLE) getString(R.string.photos_saved, s.ready, s.total, size(s.bytes)) else getString(R.string.photos_count, s.total))
            val state = app.sync.state.value
            syncButton.isEnabled = state is SyncState.Idle
            syncButton.alpha = if (syncButton.isEnabled) 1f else .5f
            val error = prefs.lastSyncError
            status.setTextColor(kit.color(if (error.isNotEmpty() && state is SyncState.Idle) R.color.danger else R.color.muted))
            status.update(when (state) {
                is SyncState.Listing -> getString(R.string.syncing_list, state.found)
                is SyncState.Downloading -> getString(R.string.syncing_download, state.done, state.total)
                SyncState.Idle -> listOfNotNull(message(this, error).takeIf { error.isNotEmpty() }, lastSync()).joinToString("\n")
            })
        }
        lifecycleScope.launch {
            val photo = withContext(Dispatchers.IO) { app.repo.all().filter { it.ready }.randomOrNull() } ?: return@launch
            val bitmap = withContext(Dispatchers.IO) { runCatching { Images.load(this@SettingsActivity, app.repo, photo, kit.dp(110), kit.dp(110), 1f).bitmap }.getOrNull() }
            cover.setImageBitmap(bitmap)
        }
        return kit.column(
            kit.row {
                addView(cover, LinearLayout.LayoutParams(kit.dp(104), kit.dp(104)))
                addView(kit.column(title, counts.apply { setPadding(0, kit.dp(4), 0, 0) }, status.apply { setPadding(0, kit.dp(4), 0, 0) }), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(18) })
            },
            Flow(this, kit.dp(10)).apply {
                addView(kit.button(getString(R.string.change_source), primary = false) { startActivity(Intent(context, SetupActivity::class.java)) })
                addView(syncButton)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(16) }
            },
        ).apply { setPadding(kit.dp(20), kit.dp(14), kit.dp(20), kit.dp(14)) }
    }

    private fun lastSync(): String = if (prefs.lastSyncOk == 0L) getString(R.string.never_synced) else getString(
        R.string.last_sync,
        DateUtils.formatDateTime(this, prefs.lastSyncOk, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
    )

    // ---- Slideshow ----

    private fun slideshow() = kit.section(
        getString(R.string.section_slideshow),
        kit.choice(
            getString(R.string.interval),
            listOf(5, 10, 15, 30, 60, 300, 900, 1800).map { it to if (it < 60) getString(R.string.seconds, it) else getString(R.string.minutes, it / 60) },
            prefs.intervalSec,
        ) { prefs.intervalSec = it },
        kit.choice(
            getString(R.string.fit),
            listOf(FitMode.PAIR to getString(R.string.fit_pair), FitMode.BLUR to getString(R.string.fit_blur), FitMode.FILL to getString(R.string.fit_fill)),
            prefs.fit,
            { getString(when (it) { FitMode.PAIR -> R.string.fit_pair_text; FitMode.BLUR -> R.string.fit_blur_text; FitMode.FILL -> R.string.fit_fill_text }) },
        ) { prefs.fit = it },
        kit.choice(
            getString(R.string.transition),
            listOf(
                Transition.FADE to R.string.tr_fade, Transition.SLIDE to R.string.tr_slide, Transition.ZOOM to R.string.tr_zoom,
                Transition.BLACK to R.string.tr_black, Transition.RANDOM to R.string.tr_random, Transition.NONE to R.string.tr_none,
            ).map { it.first to getString(it.second) },
            prefs.transition,
        ) { prefs.transition = it },
        kit.toggle(getString(R.string.motion), getString(R.string.motion_text), prefs.motion) { prefs.motion = it },
    )

    private val rtl get() = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

    private fun info() = kit.section(
        getString(R.string.section_info),
        kit.toggle(getString(R.string.show_clock), null, prefs.showClock) { prefs.showClock = it },
        kit.toggle(getString(R.string.show_date), null, prefs.showDate) { prefs.showDate = it },
        kit.toggle(getString(R.string.show_photo_date), null, prefs.showPhotoDate) { prefs.showPhotoDate = it },
        kit.toggle(getString(R.string.show_place), getString(R.string.show_place_text), prefs.showPlace) { prefs.showPlace = it },
        kit.choice(
            getString(R.string.clock_size),
            listOf(ClockSize.SMALL to getString(R.string.size_small), ClockSize.MEDIUM to getString(R.string.size_medium), ClockSize.LARGE to getString(R.string.size_large)),
            prefs.clockSize,
        ) { prefs.clockSize = it },
        kit.choice(
            getString(R.string.clock_place),
            listOf(
                ClockPlace.BOTTOM_START to if (rtl) R.string.place_br else R.string.place_bl,
                ClockPlace.BOTTOM_END to if (rtl) R.string.place_bl else R.string.place_br,
                ClockPlace.TOP_START to if (rtl) R.string.place_tr else R.string.place_tl,
                ClockPlace.TOP_END to if (rtl) R.string.place_tl else R.string.place_tr,
            ).map { it.first to getString(it.second) },
            prefs.clockPlace,
        ) { prefs.clockPlace = it },
    )

    private fun night(): View {
        val times = kit.column(
            time(R.string.night_from, { prefs.nightStartMin }) { prefs.nightStartMin = it },
            time(R.string.night_to, { prefs.nightEndMin }) { prefs.nightEndMin = it },
        )
        fun showTimes() { times.visibility = if (prefs.nightMode == NightMode.OFF) View.GONE else View.VISIBLE }
        showTimes()
        return kit.section(
            getString(R.string.section_night),
            kit.choice(
                getString(R.string.night_mode),
                listOf(NightMode.OFF to R.string.night_off, NightMode.DIM to R.string.night_dim, NightMode.CLOCK to R.string.night_clock, NightMode.BLACK to R.string.night_black)
                    .map { it.first to getString(it.second) },
                prefs.nightMode,
                { if (it == NightMode.CLOCK || it == NightMode.BLACK) getString(R.string.night_text) else "" },
            ) { prefs.nightMode = it; showTimes() },
            times,
        )
    }

    private fun time(title: Int, get: () -> Int, set: (Int) -> Unit): View {
        val h24 = DateFormat.is24HourFormat(this)
        val value = kit.text("", 18f, R.color.accent, bold = true)
        fun paint() { value.text = LocalTime.of(get() / 60, get() % 60).format(DateTimeFormatter.ofPattern(if (h24) "H:mm" else "h:mm a", Lang.of(this))) }
        paint()
        return kit.item(getString(title), end = value) {
            TimePickerDialog(this, { _, h, m -> set(h * 60 + m); paint() }, get() / 60, get() % 60, h24).show()
        }
    }

    // ---- Storage ----

    private fun storage(): View {
        val hidden = kit.item(getString(R.string.hidden_photos, 0), end = kit.button(getString(R.string.show_again), primary = false) { app.repo.unhideAll(); refresh() })
        live += {
            val count = app.repo.stats().hidden
            hidden.visibility = if (count == 0) View.GONE else View.VISIBLE
            ((hidden.getChildAt(0) as LinearLayout).getChildAt(0) as TextView).update(getString(R.string.hidden_photos, count))
        }
        val free = size(StatFs(filesDir.path).availableBytes)
        val limit = kit.choice(
            getString(R.string.cache_limit),
            listOf(500, 1024, 2048, 5120, 10240, 20480).map { it to if (it < 1024) "$it MB" else "${it / 1024} GB" },
            prefs.cacheMb,
            { getString(R.string.cache_text) + "\n" + getString(R.string.free_space, free) },
        ) { prefs.cacheMb = it; app.sync.requestTopUp() }
        if (prefs.sourceType != SourceType.GOOGLE) limit.visibility = View.GONE
        return kit.section(getString(R.string.section_storage), limit, hidden).also { section ->
            // For device albums only the hidden photos are left here, and often there are none.
            live += { section.visibility = if (limit.visibility == View.GONE && hidden.visibility == View.GONE) View.GONE else View.VISIBLE }
        }
    }

    // ---- Tablet ----

    private fun device(): View {
        val bootDetail = kit.text(getString(R.string.boot_missing), 14f, R.color.danger).apply { setPadding(kit.dp(20), 0, kit.dp(20), kit.dp(12)) }
        bootDetail.setOnClickListener { askOverlay() }
        live += { bootDetail.visibility = if (prefs.startOnBoot && !Settings.canDrawOverlays(this)) View.VISIBLE else View.GONE }
        return kit.section(
            getString(R.string.section_device),
            kit.toggle(getString(R.string.start_on_boot), getString(R.string.boot_text), prefs.startOnBoot) {
                prefs.startOnBoot = it
                if (it && !Settings.canDrawOverlays(this)) askOverlay()
                refresh()
            },
            bootDetail,
            kit.item(getString(R.string.screensaver), kit.detail(getString(R.string.screensaver_text))) { open(Intent(Settings.ACTION_DREAM_SETTINGS)) },
            kit.choice(getString(R.string.language), listOf("" to getString(R.string.lang_system), "iw" to "עברית", "en" to "English"), prefs.language) {
                prefs.language = it; recreate()
            },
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
