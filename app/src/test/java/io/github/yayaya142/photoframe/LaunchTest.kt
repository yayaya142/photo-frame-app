package io.github.yayaya142.photoframe

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.data.Prefs
import io.github.yayaya142.photoframe.show.SlideshowActivity
import io.github.yayaya142.photoframe.system.StartReceiver
import io.github.yayaya142.photoframe.ui.SettingsActivity
import io.github.yayaya142.photoframe.ui.SetupActivity
import io.github.yayaya142.photoframe.data.SourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@Config(sdk = [30, 33, 36], qualifiers = "w1280dp-h800dp-land-mdpi")
class LaunchTest : ScreenTestBase() {
    private fun open() = Robolectric.buildActivity(SlideshowActivity::class.java).setup().visible()
    private val SlideshowActivity.shown get() = controller?.slides?.slide?.photos?.map { it.id }

    @Test fun `with a source the photos come up at once`() {
        configure()
        http.offline = true
        val a = open()
        waitFor("first photo") { a.get().shown != null }
        assertNull(shadowOf(a.get()).nextStartedActivity)
        a.destroy()
    }

    @Test fun `without a source it asks for one`() {
        val a = open()
        assertEquals(SetupActivity::class.java.name, shadowOf(a.get()).nextStartedActivity.component!!.className)
        a.destroy()
    }

    @Test fun `offline with a new process keeps playing without repeats`() {
        configure()
        http.offline = true
        val seen = ArrayList<String>()
        repeat(3) {
            val a = open()
            waitFor("first photo") { a.get().shown != null }
            seen += a.get().shown!!
            a.pause().stop().destroy()
            // What was decoded ahead goes back into the round.
            waitFor("return of the prepared photo") { app.repo.all().count { it.shown } == seen.size }
        }
        assertEquals(seen.size, seen.toSet().size)
        assertEquals(seen.toSet(), PhotoRepository(ApplicationProvider.getApplicationContext(), Prefs(app)).all().filter { it.shown }.map { it.id }.toSet())
    }

    @Test fun `returning from the background continues`() {
        configure()
        val a = open()
        waitFor("first photo") { a.get().shown != null }
        val first = a.get().shown
        a.pause().stop()
        pass(60_000)
        assertEquals("nothing moves in the background", first, a.get().shown)
        a.restart().start().resume()
        waitFor("another photo") { a.get().shown != first }
        a.newIntent(Intent(Intent.ACTION_MAIN))
        assertNull(shadowOf(a.get()).nextStartedActivity)
        a.destroy()
    }

    @Test fun `photos change by themselves and by command`() {
        configure()
        app.prefs.intervalSec = 5
        val a = open()
        waitFor("first photo") { a.get().shown != null }
        val c = a.get().controller!!
        val first = a.get().shown
        waitFor("automatic change") { a.get().shown != first }
        val second = a.get().shown
        c.previous()
        waitFor("going back") { a.get().shown == first }
        c.next()
        waitFor("going forward") { a.get().shown == second }
        a.destroy()
    }

    @Test fun `setup with a link leads to the slideshow`() {
        val a = Robolectric.buildActivity(SetupActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Our trip ${FakeAlbum.LINK}")).setup()
        waitFor("connection") { a.get().isFinishing }
        assertEquals(SlideshowActivity::class.java.name, shadowOf(a.get()).nextStartedActivity.component!!.className)
        assertEquals(FakeAlbum.LINK, app.prefs.source!!.value)
        assertEquals(24, app.repo.stats().total)
        val s = open()
        waitFor("first downloaded photo") { s.get().shown != null }
        s.destroy()
    }

    @Test fun `setup explains a bad link and a dead album`() {
        val a = Robolectric.buildActivity(SetupActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://photos.google.com/album/x")).setup()
        assertTrue(app.getString(R.string.private_link) in texts(a.get()))
        http.status = 404
        val b = Robolectric.buildActivity(SetupActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, FakeAlbum.LINK)).setup()
        waitFor("error") { app.getString(R.string.connect_unavailable) in texts(b.get()) }
        assertNull(app.prefs.source)
        a.destroy(); b.destroy()
    }

    @Test fun `settings apply when returning to the photos`() {
        configure()
        val s = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        tapText(s.get(), R.string.fit_fill)
        tapText(s.get(), R.string.show_clock)
        assertEquals("FILL", Prefs(app).fit.name)
        assertFalse(Prefs(app).showClock)
        tapText(s.get(), R.string.play_now)
        assertEquals(SlideshowActivity::class.java.name, shadowOf(s.get()).nextStartedActivity.component!!.className)
        s.destroy()
    }

    /** Every choice in the settings, also after the tablet was turned with the settings open. */
    @Test fun `every option in the settings can be chosen`() {
        configure()
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        fun choices(v: android.view.View): List<android.view.View> = when {
            v.visibility != android.view.View.VISIBLE -> emptyList()
            v.hasOnClickListeners() && (v.parent as? android.view.ViewGroup)?.let { p -> (0 until p.childCount).any { p.getChildAt(it).isSelected } } == true -> listOf(v)
            v is android.view.ViewGroup -> (0 until v.childCount).flatMap { choices(v.getChildAt(it)) }
            else -> emptyList()
        }
        fun tapAll(): Int {
            val states = HashSet<String>()
            val count = choices(a.get().window.decorView).size
            for (i in 0 until count) {
                val choice = choices(a.get().window.decorView).getOrNull(i) ?: continue
                choice.performClick()
                pass(50)
                assertTrue("choice $i is marked", choice.isSelected)
                states += app.prefs.look.toString() + app.prefs.fit + app.prefs.transition + app.prefs.intervalSec + app.prefs.cacheMb
            }
            assertTrue("$count choices, ${states.size} states", states.size > 15)
            return count
        }
        val before = tapAll()
        org.robolectric.RuntimeEnvironment.setQualifiers("w800dp-h1280dp-port-hdpi")
        a.configurationChange(app.resources.configuration)
        pass(500)
        assertEquals(before, tapAll())
        a.destroy()
    }

    @Test fun `picked photos are copied and stay without a link`() {
        configure(3)
        val resolver = org.robolectric.Shadows.shadowOf(app.contentResolver)
        fun uri(i: Int, address: Int = i) = android.net.Uri.parse("content://picker/$address").also { u -> resolver.registerInputStreamSupplier(u) { photo(i).inputStream() } }
        fun add(vararg uris: android.net.Uri): Int {
            val job = app.sync.addPicked(uris.toList())
            waitFor("copying") { job.isCompleted }
            return kotlinx.coroutines.runBlocking { job.await() }
        }
        assertEquals(3, add(uri(1), uri(2), uri(3)))
        assertEquals(SourceType.PICKED, app.prefs.sourceType)
        assertEquals(3, app.repo.stats().ready)
        // A second round adds, the same photo under another address does not count twice, and a
        // photo that cannot be opened does not stop the others.
        val broken = android.net.Uri.parse("content://picker/99").also { u -> resolver.registerInputStreamSupplier(u) { "nothing".byteInputStream() } }
        assertEquals(2, add(broken, uri(2, 50), uri(4)))
        assertEquals(4, app.repo.stats().ready)
        assertEquals(null, kotlinx.coroutines.runBlocking { app.sync.sync(byUser = true) })
        assertEquals(4, app.repo.stats().ready)
        assertEquals(4, app.repo.dir.list()!!.size)
        // Starting over leaves nothing behind.
        kotlinx.coroutines.runBlocking { app.sync.clearPicked() }
        assertEquals(null, app.prefs.source)
        assertEquals(0, app.repo.dir.list()!!.size)
    }

    @Test fun `another source replaces the photo on the screen at once`() {
        configure(3)
        app.prefs.intervalSec = 1800
        val a = open()
        waitFor("first photo") { a.get().shown != null }
        a.pause() // Only covered for a moment, never stopped.
        val uri = android.net.Uri.parse("content://picker/7")
        org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { photo(7).inputStream() }
        val job = app.sync.addPicked(listOf(uri))
        waitFor("copying") { job.isCompleted }
        a.resume()
        waitFor("the chosen photo") { a.get().shown == listOf(app.repo.all().single().id) }
        a.destroy()
    }

    @Test fun `copying that lost the internet continues later`() {
        val resolver = org.robolectric.Shadows.shadowOf(app.contentResolver)
        val network = app.getSystemService(android.net.ConnectivityManager::class.java)
        val info = network.activeNetworkInfo
        val uris = (1..4).map { i -> android.net.Uri.parse("content://picker/2$i").also { u -> resolver.registerInputStreamSupplier(u) {
            if (i > 2 && network.activeNetwork == null) throw java.io.IOException("offline")
            if (i == 2) org.robolectric.Shadows.shadowOf(network).setActiveNetworkInfo(null) // It breaks off here.
            photo(i).inputStream()
        } } }
        val job = app.sync.addPicked(uris)
        waitFor("copying") { job.isCompleted }
        assertEquals(2, app.repo.stats().ready)
        assertEquals(2, app.contentResolver.persistedUriPermissions.size)
        org.robolectric.Shadows.shadowOf(network).setActiveNetworkInfo(info)
        kotlinx.coroutines.runBlocking { assertEquals(null, app.sync.sync()) }
        assertEquals(4, app.repo.stats().ready)
        assertEquals("", app.prefs.lastSyncError)
        assertEquals(0, app.contentResolver.persistedUriPermissions.size)
    }

    @Test fun `a failed pick keeps the album that works`() {
        configure(3)
        val broken = android.net.Uri.parse("content://picker/98")
        org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(broken) { "nothing".byteInputStream() }
        val job = app.sync.addPicked(listOf(broken))
        waitFor("copying") { job.isCompleted }
        assertTrue(job.isCancelled)
        assertEquals(SourceType.GOOGLE, app.prefs.sourceType)
        assertEquals(3, app.repo.stats().ready)
    }

    @Test fun `a tablet in a right-to-left language still gets English`() {
        RuntimeEnvironment.setQualifiers("+iw-ldrtl")
        configure()
        val s = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        assertTrue("Settings" in texts(s.get()))
        assertEquals(android.view.View.LAYOUT_DIRECTION_LTR, s.get().window.decorView.layoutDirection)
        s.destroy()
    }

    @Test fun `a corrupt photo is skipped and fetched again`() {
        configure(3)
        app.repo.dir.listFiles()!!.take(2).forEach { it.writeText("damaged") }
        app.prefs.lastSyncTry = System.currentTimeMillis()
        val a = open()
        waitFor("the good photo") { a.get().shown != null }
        a.destroy()
    }

    @Test fun `starts after a reboot only when allowed`() {
        configure()
        val boot = Intent(Intent.ACTION_BOOT_COMPLETED)
        fun started() = shadowOf(app).nextStartedActivity
        StartReceiver().onReceive(app, boot)
        assertNull(started())
        app.prefs.startOnBoot = true
        StartReceiver().onReceive(app, boot)
        assertNull("needs the permission", started())
        ShadowSettings.setCanDrawOverlays(true)
        StartReceiver().onReceive(app, boot)
        assertNotEquals(null, started())
    }

    @Test fun `the private link never reaches the log`() {
        configure()
        val a = open()
        waitFor("first photo") { a.get().shown != null }
        a.destroy()
        for (log in org.robolectric.shadows.ShadowLog.getLogs()) {
            assertFalse(log.msg.orEmpty().contains("goo.gl") || log.msg.orEmpty().contains("googleusercontent"))
        }
    }
}
