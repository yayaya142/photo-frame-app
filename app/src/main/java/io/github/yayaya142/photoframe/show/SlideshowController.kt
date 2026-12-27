package io.github.yayaya142.photoframe.show

import android.annotation.SuppressLint
import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.github.yayaya142.photoframe.R
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.ClockPlace
import io.github.yayaya142.photoframe.data.FitMode
import io.github.yayaya142.photoframe.data.NightMode
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.data.Transition
import io.github.yayaya142.photoframe.local.Places
import io.github.yayaya142.photoframe.sync.SyncState
import io.github.yayaya142.photoframe.system.Kiosk
import io.github.yayaya142.photoframe.system.NightSchedule
import io.github.yayaya142.photoframe.ui.Ambience
import io.github.yayaya142.photoframe.ui.Lang
import io.github.yayaya142.photoframe.ui.message
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Runs the slideshow inside [root]. Shared by the app and the screen saver. */
class SlideshowController(
    private val context: Context,
    private val root: FrameLayout,
    private val scope: CoroutineScope,
    /** Returns true when the tap was used up and must not open the controls. */
    private val onTap: () -> Boolean,
    private val onSettings: () -> Unit,
    /** 0..1, or -1 for the brightness of the system. */
    private val setBrightness: (Float) -> Unit,
) {
    private enum class Command { NEXT, PREVIOUS, RELOAD, RESUME, PAUSE }

    private val prefs = context.app.prefs
    private val repo = context.app.repo
    private val sync = context.app.sync
    private val main = Handler(Looper.getMainLooper())

    val slides = SlideView(context)
    private val cover = View(context).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
    private val overlay = OverlayView(context)
    private val waiting = TextView(context).apply {
        setTextColor(0xFFD8D5CE.toInt()); textSize = 20f; gravity = Gravity.CENTER; visibility = View.GONE
        val pad = (40 * resources.displayMetrics.density).toInt(); setPadding(pad, pad, pad, pad)
    }
    private val controls = ControlsView(
        context,
        onPrevious = { send(Command.PREVIOUS) }, onPlayPause = ::togglePause, onNext = { send(Command.NEXT) },
        onFavorite = ::toggleFavorite, onHide = ::hideCurrent, onSettings = { viewer.close(slowly = false); onSettings() },
    )

    private val viewer = PhotoViewer(context, onClosed = ::viewerClosed, onTouched = ::keepViewer, onSwipe = { if (it) next() else previous() })
    /** The photo that was opened large. */
    private var viewing: String? = null
    private val leaveViewer = Runnable { viewer.close() }
    /** Another app looks after the screen and its brightness. */
    private var kiosk = false
    private var lastTransition: Transition? = null

    private var job: Job? = null
    private var commands = Channel<Command>(Channel.UNLIMITED)
    private var prepared: Deferred<Slide?>? = null
    /** Ids of what was shown, oldest first; [cursor] is what is on the screen now. */
    private val history = ArrayList<List<String>>()
    private var cursor = -1
    private var shownSource: String? = null
    private var paused = false
    private var night = false
    private var awakeUntil = 0L
    private var stored = 0
    private var startedAt = 0L

    init {
        root.keepScreenOn = true
        root.setBackgroundColor(Color.BLACK)
        for (v in listOf(slides, viewer, cover, overlay, waiting, controls)) root.addView(v, FrameLayout.LayoutParams(-1, -1))
        listenToTouch()
        slides.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            // Turning the tablet changes which photos fit together, so the slide is built again.
            if (job != null && slides.slide != null && (r - l != or - ol || b - t != ob - ot)) send(Command.RELOAD)
        }
    }

    fun start() {
        val source = prefs.source?.key
        if (source != shownSource) {
            // Photos of an album that was replaced must not stay on the screen for another minute.
            if (shownSource != null) {
                stop()
                history.clear()
                cursor = -1
                slides.clear()
                overlay.setPhotos(emptyList())
            }
            shownSource = source
        }
        if (job?.isActive == true) return
        startedAt = SystemClock.uptimeMillis()
        stored = 0
        applySettings()
        commands = Channel(Channel.UNLIMITED)
        job = scope.launch {
            launch { tick() }
            launch { keepSynced() }
            launch { sync.arrived.collect(::welcome) }
            if (prefs.sourceType == SourceType.DEVICE_ALBUM) launch { watchDevice() }
            while (slides.width == 0 || slides.height == 0) delay(8)
            play()
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        viewing = null
        viewer.close(slowly = false)
        controls.close()
        discardPrepared()
    }

    fun release() {
        stop()
        controls.release()
        slides.clear()
    }

    private fun applySettings() {
        paused = false
        controls.setPaused(false)
        controls.place(atBottom = prefs.clockPlace == ClockPlace.TOP_START || prefs.clockPlace == ClockPlace.TOP_END)
        kiosk = Kiosk.isInCharge(context)
        slides.motion = prefs.motion
        slides.motions = prefs.motions
        slides.strength = prefs.motionStrength
        slides.border = prefs.border
        slides.tone = prefs.tone
        viewer.colors = SlideView.filterOf(prefs.tone)
        // Over many minutes the motion would be invisible and only keep the tablet warm.
        slides.slideMs = minOf(prefs.intervalSec, 60) * 1000L + prefs.transitionMs
        slides.paused = false
        overlay.live = true
        overlay.wanders = prefs.clockWanders
        overlay.apply(prefs.look)
        updateNight()
    }

    private fun send(c: Command) { commands.trySend(c) }

    // ---- The slideshow itself ----

    private suspend fun play() {
        var style = Transition.FADE
        var direction = 1
        var length = FIRST_FADE_MS
        while (true) {
            if (cursor >= history.lastIndex) {
                val slide = (prepared ?: prepare().also { prepared = it }).await()
                prepared = null
                if (slide == null) { waitForPhotos(); continue }
                history += slide.photos.map { it.id }
                while (history.size > MAX_HISTORY) history.removeAt(0)
                cursor = history.lastIndex
                display(slide, style, length, direction)
            } else {
                val slide = rebuild(history[cursor + 1])
                cursor++
                if (slide == null) continue // The photo left the album meanwhile.
                display(slide, style, length, direction)
            }
            if (prepared == null) prepared = prepare()

            var deadline = SystemClock.uptimeMillis() + prefs.intervalSec * 1000L + length
            var move: Command? = null
            while (move == null) {
                val command = if (isHeld()) commands.receive()
                else withTimeoutOrNull((deadline - SystemClock.uptimeMillis()).coerceAtLeast(0)) { commands.receive() }
                when (command) {
                    null -> move = Command.NEXT
                    Command.NEXT -> move = command
                    Command.PAUSE -> Unit
                    Command.RESUME -> deadline = SystemClock.uptimeMillis() + prefs.intervalSec * 1000L
                    Command.RELOAD -> {
                        discardPrepared()
                        rebuild(history.getOrNull(cursor).orEmpty())?.let { display(it, Transition.NONE, 0, 1) }
                        prepared = prepare()
                    }
                    Command.PREVIOUS -> {
                        while (cursor > 0) {
                            val slide = rebuild(history[--cursor]) ?: continue
                            display(slide, Transition.SLIDE, SWIPE_MS, -1)
                            deadline = SystemClock.uptimeMillis() + prefs.intervalSec * 1000L
                            break
                        }
                    }
                }
                if (command == Command.NEXT) { style = Transition.SLIDE; length = SWIPE_MS }
                else if (command == null) {
                    style = nextTransition()
                    length = if (style == Transition.NONE) 0 else prefs.transitionMs.toLong()
                }
            }
            direction = 1
        }
    }

    /** Takes turns at random, never the same twice. */
    private fun nextTransition(): Transition = prefs.transitions.let { all ->
        (all - setOfNotNull(lastTransition)).ifEmpty { all }.random().also { lastTransition = it }
    }

    private fun display(slide: Slide, transition: Transition, ms: Long, direction: Int) {
        waiting.visibility = View.GONE
        slides.show(slide, transition, ms, direction)
        overlay.setPhotos(slide.photos)
        showHeart()
        findPlaces(slide)
        if (stored == 0) slides.post {
            Log.i(TAG, "First photo ${SystemClock.uptimeMillis() - startedAt} ms after opening, ${SystemClock.uptimeMillis() - Process.getStartUptimeMillis()} ms after process start")
        }
        if (++stored % TOP_UP_EVERY == 0) sync.requestTopUp()
        if (!prefs.hintShown && stored == 2) {
            prefs.hintShown = true
            controls.say(context.getString(R.string.gesture_hint))
        }
    }

    /** Decodes the next slide while the current one is still on the screen. */
    private fun prepare(): Deferred<Slide?> {
        val w = slides.width
        val h = slides.height
        val onScreen = slides.slide?.photos?.map { it.id }.orEmpty().toSet()
        // Not in [scope]: closing the screen must not lose a slide whose photos already took their turn.
        return context.app.scope.async(Dispatchers.IO) {
            var slide: Slide? = null
            var attempts = 0
            while (slide == null && attempts++ < MAX_ATTEMPTS) {
                val first = repo.next(onScreen) ?: break
                val second = if (canPair(first, w, h)) {
                    repo.partner(first, onScreen) { canPair(it, w, h) }
                } else null
                slide = build(listOfNotNull(first, second), w, h)
            }
            slide
        }
    }

    private suspend fun rebuild(ids: List<String>): Slide? {
        val w = slides.width
        val h = slides.height
        return withContext(Dispatchers.IO) {
            val photos = ids.mapNotNull { repo.get(it) }.filter { it.ready }
            if (photos.isEmpty()) null else build(if (photos.all { canPair(it, w, h) }) photos else photos.take(1), w, h)
        }
    }

    /** Tall photos share a wide screen, wide photos share a tall one. */
    private fun canPair(p: Photo, w: Int, h: Int): Boolean {
        if (prefs.fit != FitMode.PAIR || p.width <= 0 || p.height <= 0) return false
        return if (w > h * 1.15f) p.height > p.width * 1.1f else if (h > w * 1.15f) p.width > p.height * 1.1f else false
    }

    private fun build(photos: List<Photo>, w: Int, h: Int): Slide? {
        val gap = if (photos.size > 1) 1 else 0
        val boxW = if (photos.size > 1 && w >= h) w / 2 - gap else w
        val boxH = if (photos.size > 1 && w < h) h / 2 - gap else h
        val maxCrop = when {
            prefs.fit == FitMode.FILL -> 1f
            prefs.fit == FitMode.BLUR -> MAX_CROP_WHOLE
            photos.size > 1 -> MAX_CROP_PAIR
            else -> MAX_CROP
        }
        val frames = photos.mapNotNull { photo ->
            try {
                Images.load(context, repo, photo, boxW, boxH, maxCrop).also { learn(photo, it) }
            } catch (e: Exception) {
                // Never the address: it would put a private photo into the log.
                Log.w(TAG, "Skipping a photo that cannot be read: ${e.javaClass.simpleName}")
                when {
                    prefs.sourceType == SourceType.PICKED -> repo.remove(listOf(photo.id)) // It cannot be fetched again.
                    !photo.isLocal -> repo.dropFile(photo.id)
                }
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Skipping a photo: out of memory")
                null
            }
        }
        // A pair that lost one half would leave half a screen black, so the other is framed again.
        if (photos.size > 1 && frames.size == 1) {
            frames[0].recycle()
            return build(listOf(frames[0].photo), w, h)
        }
        return if (frames.isEmpty()) null else Slide(frames.map { f -> Frame(repo.get(f.photo.id) ?: f.photo, f.bitmap, f.backdrop) })
    }

    /** Folders do not say how large a photo is; now that it is decoded, pairs can use it. */
    private fun learn(photo: Photo, frame: Frame) {
        if (photo.isLocal && (photo.width <= 0 || photo.height <= 0)) {
            repo.setDetails(photo.id, frame.bitmap.width, frame.bitmap.height, photo.place)
        }
    }

    /** Looking up a place may need the network, so it happens while the photo is already shown. */
    private fun findPlaces(slide: Slide) {
        if (!prefs.showPlace) return
        val unknown = slide.photos.filter { it.isLocal && it.place == null }.ifEmpty { return }
        scope.launch {
            val photos = withContext(Dispatchers.IO) {
                for (p in unknown) {
                    val now = repo.get(p.id) ?: continue
                    Places.find(context, now, Lang.of(context))?.let { repo.setDetails(now.id, now.width, now.height, it) }
                }
                slide.photos.map { repo.get(it.id) ?: it }
            }
            if (slides.slide === slide && viewing == null) overlay.setPhotos(photos)
        }
    }

    private fun discardPrepared() {
        val old = prepared ?: return
        prepared = null
        // These photos were not seen and keep their turn.
        context.app.scope.launch {
            old.await()?.let { repo.unshow(it.photos.map { p -> p.id }); it.recycle() }
        }
    }

    private suspend fun waitForPhotos() {
        do {
            // While something is still on the screen it simply stays there.
            if (slides.slide == null) { waiting.text = waitingText(); waiting.visibility = View.VISIBLE }
            val seen = repo.changes.value
            withTimeoutOrNull(1000) { while (repo.changes.value == seen) delay(100) }
        } while (repo.stats().ready == 0)
    }

    private fun waitingText(): String {
        val error = prefs.lastSyncError
        return when {
            sync.state.value !is SyncState.Idle -> context.getString(R.string.waiting_first)
            prefs.sourceType.synced && !sync.isOnline() -> context.getString(R.string.waiting_offline)
            error.isNotEmpty() -> message(context, error)
            else -> context.getString(R.string.waiting_nothing)
        }
    }

    // ---- Around it ----

    private suspend fun tick() {
        while (true) {
            overlay.refresh()
            updateNight()
            // Exactly on the minute for the clock; in between only for the end of a night-time peek.
            delay(minOf(10_000, MINUTE - System.currentTimeMillis() % MINUTE))
        }
    }

    /** The first photo never waits for this. */
    private suspend fun keepSynced() {
        delay(1500)
        while (true) {
            val every = prefs.checkEvery
            // After a failure it tries again sooner, but a server that is off all night is not asked every minute.
            val wait = if (prefs.lastSyncError.isEmpty()) every else minOf(every, if (every > 6 * 60) 60 else 10)
            if (every > 0 && sync.isDue(wait * MINUTE)) sync.request()
            delay(MINUTE)
        }
    }

    private fun welcome(count: Int) {
        if (count > 0 && viewing == null && !nightHold()) controls.say(context.resources.getQuantityString(R.plurals.arrived, count, count))
    }

    private suspend fun watchDevice() {
        val changed = Channel<Unit>(Channel.CONFLATED)
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) { changed.trySend(Unit) }
        }
        context.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        try {
            for (ignored in changed) { delay(5_000); changed.tryReceive(); sync.request() }
        } finally {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    private fun isHeld() = paused || viewing != null || nightHold()
    private fun nightActive() = night && SystemClock.elapsedRealtime() >= awakeUntil
    private fun nightHold() = nightActive() && (prefs.nightMode == NightMode.CLOCK || prefs.nightMode == NightMode.BLACK)

    private var appliedNight: Pair<Boolean, NightMode>? = null
    private fun updateNight() {
        val now = LocalTime.now()
        night = prefs.nightMode != NightMode.OFF &&
            NightSchedule.isNight(now.hour * 60 + now.minute, prefs.nightStartMin, prefs.nightEndMin)
        val state = nightActive() to prefs.nightMode
        if (state == appliedNight) return
        val first = appliedNight == null
        appliedNight = state
        val dark = when {
            !state.first -> 0f
            state.second == NightMode.DIM -> if (kiosk) NIGHT_COVER_ALONE else NIGHT_COVER
            else -> 1f
        }
        if (first) cover.alpha = dark else cover.animate().alpha(dark).setDuration(1200)
        overlay.nightClock = state.first && state.second == NightMode.CLOCK
        overlay.visibility = if (state.first && state.second == NightMode.BLACK) View.INVISIBLE else View.VISIBLE
        if (nightHold()) viewer.close(slowly = false)
        // The kiosk sets the brightness of the whole tablet, and this would silently overrule it.
        setBrightness(if (!state.first || kiosk) -1f else if (state.second == NightMode.DIM) .04f else .01f)
        holdOrGoOn()
    }

    private fun holdOrGoOn() {
        slides.paused = isHeld()
        send(if (isHeld()) Command.PAUSE else Command.RESUME)
    }

    private fun togglePause() {
        paused = !paused
        controls.setPaused(paused)
        holdOrGoOn()
    }

    private fun hideCurrent() {
        val ids = chosen().ifEmpty { return }
        repo.setHidden(ids, true)
        next()
        controls.say(context.getString(R.string.hidden), context.getString(R.string.undo)) {
            repo.setHidden(ids, false)
            previous()
        }
    }

    /** What the buttons are about: the photo that is open large, or all that are on the screen. */
    private fun chosen(): List<String> = viewing?.let(::listOf) ?: slides.slide?.photos?.map { it.id }.orEmpty()

    private fun toggleFavorite() {
        val ids = chosen().ifEmpty { return }
        repo.setFavorite(ids, ids.any { repo.get(it)?.favorite == false })
        showHeart()
    }

    private fun showHeart() = controls.setFavorite(chosen().let { ids -> ids.isNotEmpty() && ids.all { repo.get(it)?.favorite == true } })

    fun next() { viewer.close(slowly = false); send(Command.NEXT) }
    fun previous() { viewer.close(slowly = false); send(Command.PREVIOUS) }

    // ---- One photo, large ----

    val isViewing get() = viewer.isOpen

    /** Opens a photo of the slide whole and large. The slideshow waits meanwhile. */
    fun view(index: Int) {
        val photo = slides.slide?.photos?.getOrNull(index) ?: return
        if (viewing != null) return
        viewing = photo.id
        holdOrGoOn()
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try { Images.small(context, repo, repo.get(photo.id) ?: photo, max(Images.cacheEdge(context), max(slides.width, slides.height)), Images.hardware) }
                catch (e: Exception) { Log.w(TAG, "Cannot open a photo: ${e.javaClass.simpleName}"); null }
                catch (e: OutOfMemoryError) { null }
            }
            if (bitmap == null || viewing != photo.id || job?.isActive != true) {
                bitmap?.recycle()
                if (viewing == photo.id) viewerClosed()
                return@launch
            }
            overlay.setPhotos(listOf(repo.get(photo.id) ?: photo))
            viewer.open(bitmap, slides.placeOf(index))
            showHeart()
            keepViewer()
        }
    }

    /** A frame that was left with a photo open goes on by itself. */
    private fun keepViewer() {
        main.removeCallbacks(leaveViewer)
        main.postDelayed(leaveViewer, MINUTE)
    }

    private fun viewerClosed() {
        main.removeCallbacks(leaveViewer)
        if (viewing == null) return
        viewing = null
        overlay.setPhotos(slides.slide?.photos.orEmpty())
        showHeart()
        holdOrGoOn()
    }

    /** On one of two photos a tap opens it, together with the buttons. */
    private fun tapAt(x: Float, y: Float) {
        val pair = (slides.slide?.frames?.size ?: 0) > 1
        val open = pair && !nightHold() && !controls.isOpen && !slides.isTransitioning
        val index = if (open) slides.frameAt(x, y) else 0
        root.performClick()
        if (open && controls.isOpen) view(index)
    }

    /** The settings take their colors from the photo they were opened over. */
    private fun prepareAmbience() {
        val photo = slides.slide?.photos?.firstOrNull() ?: return
        if (context.app.ambience?.photoId == photo.id) return
        scope.launch(Dispatchers.IO) { Ambience.of(context, photo)?.let { context.app.ambience = it } }
    }

    fun tap() {
        if (nightHold()) { awakeUntil = SystemClock.elapsedRealtime() + 3 * MINUTE; updateNight(); return }
        if (onTap()) return
        if (controls.isOpen) controls.close() else { controls.open(); prepareAmbience() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun listenToTouch() {
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { tapAt(e.x, e.y); return true }
            override fun onLongPress(e: MotionEvent) { if (!nightHold()) view(slides.frameAt(e.x, e.y)) }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = e2.x - (e1 ?: return false).x
                if (abs(dx) < 40 * context.resources.displayMetrics.density || abs(dx) < abs(e2.y - e1.y)) return false
                if (dx < 0) next() else previous()
                return true
            }
        })
        root.setOnClickListener { tap() }
        root.contentDescription = context.getString(R.string.app_name)
        root.setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
    }

    companion object {
        const val TAG = "PhotoFrame"
        const val MINUTE = 60_000L
        /** How much of the light the night takes, besides the brightness of the screen. */
        const val NIGHT_COVER = .4f
        /** The same without the help of a darker screen. */
        const val NIGHT_COVER_ALONE = .72f
        const val FIRST_FADE_MS = 350L
        const val SWIPE_MS = 420L
        const val MAX_HISTORY = 60
        const val MAX_ATTEMPTS = 8
        const val TOP_UP_EVERY = 10
        /** Lets an ordinary 4:3 photo fill a 16:10 tablet instead of getting two thin strips. */
        const val MAX_CROP = .175f
        /** "Nothing is cut off": only a difference nobody can see. */
        const val MAX_CROP_WHOLE = .02f
        const val MAX_CROP_PAIR = .34f
    }
}
