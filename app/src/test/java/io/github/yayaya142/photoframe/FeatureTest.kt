package io.github.yayaya142.photoframe

import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.children
import io.github.yayaya142.photoframe.data.ClockPlace
import io.github.yayaya142.photoframe.data.FitMode
import io.github.yayaya142.photoframe.data.Motion
import io.github.yayaya142.photoframe.data.MotionStrength
import io.github.yayaya142.photoframe.data.NightMode
import io.github.yayaya142.photoframe.data.PhotoDb
import io.github.yayaya142.photoframe.data.Transition
import io.github.yayaya142.photoframe.show.OverlayView
import io.github.yayaya142.photoframe.show.Slide
import io.github.yayaya142.photoframe.show.SlideView
import io.github.yayaya142.photoframe.show.SlideshowActivity
import io.github.yayaya142.photoframe.system.Kiosk
import io.github.yayaya142.photoframe.system.NudgeActivity
import io.github.yayaya142.photoframe.system.StartReceiver
import io.github.yayaya142.photoframe.ui.Samples
import io.github.yayaya142.photoframe.ui.SettingsActivity
import kotlinx.coroutines.runBlocking
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowUsageStatsManager

/** What came with version 2. */
class FeatureTest : ScreenTestBase() {
    private fun open() = Robolectric.buildActivity(SlideshowActivity::class.java).setup().visible()
    private val SlideshowActivity.photos get() = controller?.slides?.slide?.photos?.map { it.id }.orEmpty()
    private val ActivityController<SlideshowActivity>.slides get() = get().controller!!.slides

    private fun ActivityController<SlideshowActivity>.touch(x: Float, y: Float) {
        val root = get().window.decorView
        val at = SystemClock.uptimeMillis()
        for ((action, later) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L)) {
            val e = MotionEvent.obtain(at, at + later, action, x, y, 0)
            root.dispatchTouchEvent(e); e.recycle()
            pass(40)
        }
    }

    /** To look at, when SCREENSHOTS names a folder. */
    private fun keep(view: View, name: String) {
        val folder = System.getenv("SCREENSHOTS") ?: return
        java.io.File(folder).mkdirs()
        java.io.File(folder, "$name.png").outputStream().use { shot(view).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun openWithPair(): ActivityController<SlideshowActivity> {
        RuntimeEnvironment.setQualifiers("en-w1280dp-h800dp-land-hdpi")
        configure()
        app.prefs.fit = FitMode.PAIR
        app.prefs.intervalSec = 5
        val a = open()
        waitFor("a photo") { a.get().photos.isNotEmpty() }
        var tries = 0
        while (a.get().photos.size < 2 && tries++ < 24) {
            val before = a.slides.slide
            a.get().controller!!.next()
            waitFor("the next photo") { a.slides.slide !== before }
        }
        assertEquals(2, a.get().photos.size)
        repeat(5) { pass(200); shot(a.get().window.decorView) } // Drawing is what ends a transition.
        return a
    }

    @Test fun `a tap on one of two photos opens it, and the buttons mean that one`() {
        val a = openWithPair()
        val c = a.get().controller!!
        val pair = a.get().photos
        a.touch(a.slides.width * .8f, a.slides.height * .5f)
        waitFor("the large photo") { c.isViewing }
        pass(1_000); keep(a.get().window.decorView, "large")
        pass(20_000)
        assertEquals("the slideshow waits", pair, a.get().photos)
        find(a.get()) { it.contentDescription == app.getString(R.string.favorite) }?.performClick() ?: run {
            c.tap(); pass(300); find(a.get()) { it.contentDescription == app.getString(R.string.favorite) }!!.performClick()
        }
        assertEquals(listOf(false, true), pair.map { app.repo.get(it)!!.favorite })
        find(a.get()) { it.contentDescription == app.getString(R.string.hide) }!!.performClick()
        assertEquals(listOf(false, true), pair.map { app.repo.get(it)!!.hidden })
        assertFalse(c.isViewing)
        waitFor("the slideshow goes on") { a.get().photos != pair }
        a.destroy()
    }

    @Test fun `a photo that was left open closes by itself`() {
        val a = openWithPair()
        val pair = a.get().photos
        a.get().controller!!.view(0)
        waitFor("the large photo") { a.get().controller!!.isViewing }
        pass(61_000)
        waitFor("closing") { !a.get().controller!!.isViewing }
        waitFor("the slideshow goes on") { a.get().photos != pair }
        a.get().controller!!.view(0)
        waitFor("the large photo") { a.get().controller!!.isViewing }
        a.get().findViewById<View>(R.id.settings_button).performClick()
        assertFalse("the settings close it", a.get().controller!!.isViewing)
        a.get().controller!!.view(0)
        a.pause().stop()
        assertFalse("coming back shows the slideshow", a.get().controller!!.isViewing)
        a.destroy()
    }

    @Test fun `the clock visits all corners and always comes back from a breath`() {
        for (home in ClockPlace.entries) {
            val day = (0L..23L).map { OverlayView.cornerAt(home, it) }
            assertEquals("each corner gets a quarter of the day", setOf(6), day.groupingBy { it }.eachCount().values.toSet())
            assertEquals(4, day.toSet().size)
        }
        val a = openWithPair()
        val screen = a.get().window.decorView
        fun overlay(v: View): OverlayView? = v as? OverlayView ?: (v as? ViewGroup)?.children?.firstNotNullOfOrNull { overlay(it) }
        val overlay = overlay(screen)!!
        val words = overlay.children.first { it is FrameLayout }
        val before = a.get().photos
        waitFor("the next photo") { pass(1_000); a.get().photos != before }
        waitFor("a whole breath") { pass(500); words.alpha == 1f && words.scaleX == 1f && overlay.alpha == 1f }
        // The hour of another corner has come: it moves there and is fully visible again.
        val clock = (words as ViewGroup).getChildAt(0)
        fun gravity() = (clock.layoutParams as FrameLayout.LayoutParams).gravity
        overlay.wanders = false
        val now = ZonedDateTime.now().let { it.toLocalDate().toEpochDay() + it.hour }
        val home = ClockPlace.BOTTOM_START
        overlay.apply(app.prefs.look.copy(corner = home))
        val old = gravity()
        overlay.wanders = true
        overlay.refresh()
        if (OverlayView.cornerAt(home, now) != home) waitFor("the other corner") { pass(500); gravity() != old }
        waitFor("being visible again") { pass(500); overlay.alpha == 1f }
        a.destroy()
    }

    /** At the start the old photo, at the end the new one, in between both or black: never a hole. */
    @Test fun `every transition and motion draws from the old photo to the new one`() {
        RuntimeEnvironment.setQualifiers("en-w640dp-h400dp-land-mdpi")
        val view = SlideView(app).apply { ownsFrames = false; layout(0, 0, 640, 400) }
        val samples = runBlocking { Samples.scenes(wide = true) }
        var now = 1_000L
        view.clock = { now }
        fun corners() = shot(view).let { b -> listOf(5 to 5, 634 to 5, 5 to 394, 634 to 394, 320 to 200).map { (x, y) -> b.getPixel(x, y) } }
        view.motion = false
        view.show(samples.full(0), Transition.NONE, 0); val old = corners()
        view.show(samples.full(1), Transition.NONE, 0); val new = corners()
        fun near(a: List<Int>, b: List<Int>) = a.zip(b).all { (p, q) -> listOf(Color.red(p) - Color.red(q), Color.green(p) - Color.green(q), Color.blue(p) - Color.blue(q)).all { it in -14..14 } }
        for (t in Transition.moving) {
            view.show(samples.full(0), Transition.NONE, 0)
            view.show(samples.full(1), t, 1000)
            assertTrue("$t begins with the old photo", near(corners(), old))
            now += 380; keep(view, "transition-$t")
            now += 120; val middle = corners()
            assertTrue("$t is on its way", middle != old && middle != new)
            now += 499; assertTrue("$t ends with the new photo", near(corners(), new))
            now += 1; assertEquals("$t is over", new, corners())
            assertFalse(view.isTransitioning)
        }
        view.motion = true
        for (m in Motion.entries) for (s in MotionStrength.entries) {
            view.motions = setOf(m); view.strength = s; view.slideMs = 1000
            view.show(samples.full(0), Transition.NONE, 0)
            val seen = (0..12).map { shot(view).also { now += 100 } }
            assertTrue("$m moves", !seen[0].sameAs(seen[4]))
            assertTrue("$m leaves no gap", seen.all { b -> listOf(0 to 0, 639 to 0, 0 to 399, 639 to 399).all { (x, y) -> b.getPixel(x, y) != Color.BLACK } })
        }
    }

    @Test fun `settings and favorites of version 1 are carried over`() {
        app.prefs.raw.edit().putString("transition", "RANDOM").commit()
        assertEquals(setOf(Transition.FADE, Transition.SLIDE, Transition.ZOOM, Transition.BLACK), app.prefs.transitions)
        app.prefs.raw.edit().putString("transition", "NONE").commit()
        assertEquals(setOf(Transition.NONE), app.prefs.transitions)
        app.prefs.transitions = setOf(Transition.FLIP, Transition.WIPE)
        assertEquals(setOf(Transition.FLIP, Transition.WIPE), app.prefs.transitions)

        app.deleteDatabase("photos.db")
        app.getDatabasePath("photos.db").parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("photos.db"), null).use { db ->
            db.execSQL("CREATE TABLE photo(source TEXT NOT NULL, id TEXT NOT NULL, url TEXT NOT NULL, w INTEGER NOT NULL, h INTEGER NOT NULL, taken INTEGER NOT NULL, tz INTEGER, file TEXT, bytes INTEGER NOT NULL DEFAULT 0, shown INTEGER NOT NULL DEFAULT 0, lastShown INTEGER NOT NULL DEFAULT 0, hidden INTEGER NOT NULL DEFAULT 0, place TEXT, PRIMARY KEY(source, id)) WITHOUT ROWID")
            db.insert("photo", null, ContentValues().apply { put("source", "s"); put("id", "a"); put("url", "net:Trip/a.jpg"); put("w", 4); put("h", 3); put("taken", 5); put("file", "f"); put("hidden", 1) })
            db.version = 1
        }
        PhotoDb(app).use { db ->
            val photo = db.load("s").single()
            assertTrue(photo.hidden); assertFalse(photo.favorite); assertEquals("Trip", photo.folder)
            db.save("s", listOf(photo.copy(favorite = true)))
            assertTrue(db.load("s").single().favorite)
        }
    }

    private fun installKiosk() = shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = Kiosk.PACKAGE
        applicationInfo = ApplicationInfo().apply { packageName = Kiosk.PACKAGE; enabled = true }
    })

    @Test fun `beside the kiosk it leaves the screen and the start to it`() {
        configure()
        app.prefs.startOnBoot = true
        ShadowSettings.setCanDrawOverlays(true)
        app.prefs.nightMode = NightMode.DIM; app.prefs.nightStartMin = 0; app.prefs.nightEndMin = 1439
        fun brightness(): Float { val a = open(); waitFor("a photo") { a.get().photos.isNotEmpty() }; return a.get().window.attributes.screenBrightness.also { a.destroy() } }
        assertNotEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, brightness())
        installKiosk()
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, brightness())
        StartReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedActivity)
        app.prefs.kiosk = false
        StartReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNotEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test fun `beside the kiosk a lock screen without a code is closed, one with a code is not`() {
        configure(3)
        val lock = app.getSystemService(KeyguardManager::class.java)
        fun closes(kiosk: Boolean, code: Boolean): Boolean {
            ShadowLog.clear()
            app.prefs.kiosk = kiosk
            shadowOf(lock).setKeyguardLocked(true)
            shadowOf(lock).setIsDeviceSecure(code)
            val a = open()
            pass(3_000)
            // Android tells only those who asked.
            shadowOf(lock).setKeyguardLocked(false)
            pass(100)
            a.pause().stop().destroy()
            return ShadowLog.getLogsForTag("PhotoFrame").any { "without a code closed" in it.msg }
        }
        assertFalse("without the kiosk", closes(kiosk = true, code = false))
        installKiosk()
        assertFalse("switched off", closes(kiosk = false, code = false))
        assertFalse("with a code", closes(kiosk = true, code = true))
        assertTrue(closes(kiosk = true, code = false))
    }

    @Test fun `the kiosk is reminded only when it cannot see the photos`() {
        configure()
        installKiosk()
        val list = shadowOf(app.getSystemService(UsageStatsManager::class.java))
        fun event(type: Int) = list.addEvent(ShadowUsageStatsManager.EventBuilder.buildEvent().setPackage(app.packageName).setTimeStamp(System.currentTimeMillis() - 1000).setEventType(type).build())
        event(UsageEvents.Event.ACTIVITY_RESUMED)
        val a = open()
        waitFor("a photo") { a.get().photos.isNotEmpty() }
        repeat(20) { pass(500) }
        assertNull("not without a reason", shadowOf(a.get()).nextStartedActivity)
        event(UsageEvents.Event.ACTIVITY_STOPPED)
        assertFalse(Kiosk.seesPhotos(app))
        var next: Intent? = null
        waitFor("the reminder") { next = shadowOf(a.get()).nextStartedActivity; next != null }
        assertEquals(NudgeActivity::class.java.name, next?.component?.className)
        val nudge = Robolectric.buildActivity(NudgeActivity::class.java).setup()
        assertEquals(SlideshowActivity::class.java.name, shadowOf(nudge.get()).nextStartedActivity?.component?.className)
        assertFalse("it waits behind", nudge.get().isFinishing)
        nudge.pause().resume()
        assertTrue("alone it leaves", nudge.get().isFinishing)
        event(UsageEvents.Event.ACTIVITY_RESUMED)
        while (shadowOf(a.get()).nextStartedActivity != null) Unit
        repeat(20) { pass(500) }
        assertNull("not again", shadowOf(a.get()).nextStartedActivity)
        a.destroy()
    }

    @Test fun `many choices at once, but never none`() {
        configure()
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        fun click(label: String) { var v: View = find(a.get()) { it is android.widget.TextView && it.text.toString() == label } ?: error("No $label in ${texts(a.get())}"); while (!v.hasOnClickListeners()) v = v.parent as View; v.performClick() }
        click("Flip")
        assertEquals(setOf(Transition.FADE, Transition.FLIP), app.prefs.transitions)
        click("✓ Fade"); click("✓ Flip")
        assertEquals(setOf(Transition.NONE), app.prefs.transitions)
        click("Push")
        assertEquals(setOf(Transition.PUSH), app.prefs.transitions)
        tapText(a.get(), R.string.select_all)
        assertEquals(Transition.moving.toSet(), app.prefs.transitions)
        tapText(a.get(), R.string.select_all) // Now that of the motions.
        assertEquals(Motion.entries.toSet(), app.prefs.motions)
        a.destroy()
    }
}
