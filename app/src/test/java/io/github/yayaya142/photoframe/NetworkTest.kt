package io.github.yayaya142.photoframe

import android.widget.EditText
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.network.NetworkAddress
import io.github.yayaya142.photoframe.network.NetworkException
import io.github.yayaya142.photoframe.network.NetworkException.Reason
import io.github.yayaya142.photoframe.network.NetworkFile
import io.github.yayaya142.photoframe.network.NetworkListing
import io.github.yayaya142.photoframe.network.NetworkLogin
import io.github.yayaya142.photoframe.network.NetworkOpener
import io.github.yayaya142.photoframe.network.NetworkReader
import io.github.yayaya142.photoframe.network.SmbOpener
import io.github.yayaya142.photoframe.sync.SyncError
import io.github.yayaya142.photoframe.ui.SetupActivity
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.Robolectric

class NetworkTest : ScreenTestBase() {
    private val files = linkedMapOf("a.jpg" to 1, "Trip/b.jpg" to 2, "Trip/c.jpg" to 3)
    private var failure: Reason? = null
    private var complete = true
    private val logins = ArrayList<NetworkLogin>()
    private val fake = NetworkOpener { login ->
        logins += login
        if (login.password != "right") throw NetworkException(Reason.DENIED)
        object : NetworkReader {
            override fun list(onProgress: (Int) -> Unit): NetworkListing {
                failure?.let { throw NetworkException(it) }
                return NetworkListing(files.map { NetworkFile(it.key, 1000L + it.value, 1_600_000_000_000) }, complete)
            }
            override fun read(path: String, to: OutputStream) = to.write(Painted.jpeg(files.getValue(path), 5000, 3000))
            override fun close() = Unit
        }
    }
    /** With three-button navigation a 1280x800 tablet leaves this much. */
    @org.robolectric.annotation.Config(qualifiers = "w1280dp-h690dp-land-mdpi")
    @Test fun `every kind of source is visible without scrolling`() {
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().visible(); pass(500)
        val scroll = a.get().findViewById<android.view.View>(R.id.page_scroll)
        assertFalse("the first screen scrolls", scroll.canScrollVertically(1))
        a.destroy()
    }

    private fun sync(): SyncError? = runBlocking { app.sync.sync() }

    @Test fun `addresses are understood however they are written`() {
        for (text in listOf("nas.local/Photos/Our Family", "\\\\nas.local\\Photos\\Our Family\\", "smb://nas.local/Photos/Our Family", "SMB://nas.local//Photos/Our Family/"))
            assertEquals(NetworkAddress("nas.local", 445, "Photos", "Our Family"), NetworkAddress.parse(text))
        assertEquals("10.0.0.5:4450/P", NetworkAddress.parse("10.0.0.5:4450/P").toString())
        for (bad in listOf("", "nas", "nas/", "user:secret@nas/Photos", "nas/Photos/../Private", "nas:0/P", "nas:99999/P", "nas:/P", "http://nas/Photos")) assertNull(bad, NetworkAddress.parse(bad))
    }

    @Test fun `a folder is connected once and then follows by itself`() {
        app.networkOpener = fake
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().visible()
        tapText(a.get(), R.string.net_title)
        fun type(hint: Int, text: String) = (find(a.get()) { it is EditText && it.hint == app.getString(hint) } as EditText).setText(text)
        type(R.string.net_address, "\\\\nas\\Photos"); type(R.string.net_user, "me")
        tapText(a.get(), R.string.start_slideshow)
        assertTrue(app.getString(R.string.net_no_password) in texts(a.get()))
        type(R.string.net_password, "wrong")
        val hidden = find(a.get()) { it is EditText && it.hint == app.getString(R.string.net_password) } as EditText
        assertEquals("the password is covered on the screen", "\u2022".repeat(5), hidden.transformationMethod.getTransformation("wrong", hidden).toString())
        tapText(a.get(), R.string.start_slideshow)
        waitFor("the refusal") { app.getString(R.string.net_denied) in texts(a.get()) }
        assertNull(app.prefs.source); assertNull(app.networkStore.login)
        type(R.string.net_password, "right")
        tapText(a.get(), R.string.start_slideshow)
        waitFor("connection") { a.get().isFinishing }
        waitFor("photos") { app.repo.stats().ready == 3 }
        assertEquals("Photos", app.prefs.source!!.title)
        val photo = app.repo.all()[0]
        assertTrue("kept in screen size", photo.width in 1000..4999 && photo.width * 3000 / 5000 in photo.height - 1..photo.height + 1)
        assertFalse("the password stays out of the settings", app.prefs.raw.all.toString().contains("right"))
        assertTrue(app.getSharedPreferences("network_folder", 0).getString("password", "")!!.startsWith("locked:"))

        files["new.jpg"] = 4; files.remove("a.jpg")
        assertNull(sync()); assertEquals(3, app.repo.stats().ready)
        val before = app.repo.all()
        assertNull(sync()); assertEquals("nothing is read twice", before, app.repo.all())
        // The computer is off, the disk is not mounted, or half of it cannot be read: nothing is lost.
        for (r in Reason.entries) { failure = r; assertEquals("NET_$r", sync()!!.name) }
        failure = null; complete = false; files.remove("new.jpg"); assertEquals(SyncError.PARTIAL, sync())
        files.clear(); assertEquals(SyncError.EMPTY, sync())
        assertEquals(3, app.repo.stats().ready)
        a.destroy()
    }

    @Test fun `a saved password goes only to its own server, and leaves with the source`() {
        app.networkOpener = fake
        runBlocking { app.sync.connect(Source(SourceType.NETWORK, "nas/Photos", "Photos"), NetworkLogin("nas/Photos", "me", "right")) }
        logins.clear()
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().visible()
        tapText(a.get(), R.string.net_title)
        assertFalse("right" in texts(a.get()))
        (find(a.get()) { it is EditText && it.hint == app.getString(R.string.net_address) } as EditText).setText("other/Photos")
        tapText(a.get(), R.string.start_slideshow)
        assertTrue(app.getString(R.string.net_no_password) in texts(a.get()))
        assertTrue(logins.none { it.address.startsWith("other") })
        a.destroy()
        runBlocking { app.sync.connect(Source(SourceType.GOOGLE, FakeAlbum.LINK, "")) }
        assertNull(app.networkStore.login)
    }

    /** Against a real server: tools/samba.sh /tmp/photos && SMB_TEST=/tmp/photos ./gradlew testDebugUnitTest --tests '*NetworkTest*' */
    @Test fun `a real server`() {
        val dir = File(System.getenv("SMB_TEST").also { assumeTrue(it != null) }!!)
        dir.listFiles()!!.forEach { it.deleteRecursively() }
        fun put(path: String, i: Int) = File(dir, path).apply { parentFile!!.mkdirs(); writeBytes(Painted.jpeg(i, 2400, 1600)) }
        put("one.jpg", 1); put("Trip 2024/טיול/two.JPG", 2); put("@eaDir/thumb.jpg", 3); put(".hidden/x.jpg", 3); File(dir, "notes.txt").writeText("no"); File(dir, "empty.jpg").writeText("")
        fun login(share: String, user: String = "frame", password: String = "test-password") = NetworkLogin("127.0.0.1:4450/$share", user, password)
        fun reason(l: NetworkLogin) = assertThrows(NetworkException::class.java) { SmbOpener.open(l).use { it.list {} } }.reason

        for (share in listOf("Photos", "Secret")) SmbOpener.open(login(share)).use { r ->
            assertEquals(share, setOf("one.jpg", "Trip 2024/טיול/two.JPG"), r.list {}.files.map { it.path }.toSet())
            val out = java.io.ByteArrayOutputStream(); r.read("Trip 2024/טיול/two.JPG", out)
            assertTrue(out.toByteArray().contentEquals(File(dir, "Trip 2024/טיול/two.JPG").readBytes()))
        }
        SmbOpener.open(login("Photos/Trip 2024")).use { assertEquals(listOf("Trip 2024/טיול/two.JPG"), it.list {}.files.map { f -> f.path }) }
        assertEquals(Reason.DENIED, reason(login("Photos", password = "wrong")))
        assertEquals("a server that lets everyone in cannot prove who it is", Reason.DENIED, reason(login("Open", user = "nobody-here")))
        assertEquals(Reason.MISSING, reason(login("Nothing")))
        assertEquals(Reason.MISSING, reason(login("Photos/Nothing")))
        assertEquals(Reason.UNREACHABLE, reason(NetworkLogin("127.0.0.1:4451/Photos", "frame", "x")))

        runBlocking { app.sync.connect(Source(SourceType.NETWORK, login("Photos").address, "Photos"), login("Photos")) }
        assertNull(sync()); assertEquals(2, app.repo.stats().ready)
        put("three.jpg", 5); File(dir, "one.jpg").delete()
        assertNull(sync())
        assertEquals(setOf("net:three.jpg", "net:Trip 2024/טיול/two.JPG"), app.repo.all().map { it.url }.toSet())
        assertEquals(2, app.repo.stats().ready)
        assertNotNull(app.networkStore.login)
    }
}
