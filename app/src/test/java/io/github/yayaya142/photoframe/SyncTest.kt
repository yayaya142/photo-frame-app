package io.github.yayaya142.photoframe

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.data.Prefs
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.sync.PhotoDownload
import io.github.yayaya142.photoframe.sync.SyncEngine
import io.github.yayaya142.photoframe.sync.SyncError
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val prefs = Prefs(app)
    private var repo = PhotoRepository(app, prefs)
    private val http = FakeHttp(40, pageSize = 15)
    private val image = ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    private val downloads = AtomicInteger()
    private var body: () -> Pair<Long, ByteArray> = { image.size.toLong() to image }
    private var time = 1_000_000_000L
    private var free = 100L shl 30
    private lateinit var engine: SyncEngine

    @Before fun connect() {
        // Robolectric has to load its native image code on the test's own thread.
        java.io.File(app.cacheDir, "warm.jpg").apply { writeBytes(image) }.let { check(Images.isImage(it)) }
        engine = newEngine()
        runBlocking { engine.connect(Source(SourceType.GOOGLE, "Album: ${FakeAlbum.LINK}", "")) }
        sync()
    }

    private fun newEngine() = SyncEngine(
        app, prefs, repo, CoroutineScope(Job() + Dispatchers.Default), AlbumClient(http, 0),
        PhotoDownload { url, use ->
            assertTrue(Regex(".*=w\\d+-h\\d+").matches(url))
            downloads.incrementAndGet()
            body().let { (length, bytes) -> use(length, bytes.inputStream()) }
        },
        { free }, { time },
    )

    private fun sync(byUser: Boolean = false) = runBlocking { engine.sync(byUser) }
    private fun files() = repo.dir.list().orEmpty().size

    @Test fun `first sync stores everything`() {
        assertEquals(40, repo.stats().total)
        assertEquals(40, repo.stats().ready)
        assertEquals(40, files())
        assertEquals("", prefs.lastSyncError)
        assertEquals(FakeAlbum.LINK, prefs.source!!.value)
    }

    @Test fun `nothing is downloaded twice`() {
        val before = downloads.get()
        assertNull(sync())
        assertEquals(before, downloads.get())
    }

    @Test fun `added photos appear and removed ones leave`() {
        http.items = (5 until 45).toList()
        assertNull(sync())
        assertEquals((5 until 45).map { FakeAlbum.id(it) }.toSet(), repo.all().map { it.id }.toSet())
        assertEquals(40, files())
    }

    @Test fun `failures never delete`() {
        fun unchanged(expected: SyncError, setup: () -> Unit) {
            setup()
            assertEquals(expected, sync())
            assertEquals(expected.name, prefs.lastSyncError)
            assertEquals(40, repo.stats().ready)
        }
        val ok = prefs.lastSyncOk
        time += 5000
        unchanged(SyncError.UNAVAILABLE) { http.status = 404 }
        http.status = 200
        unchanged(SyncError.FORMAT) { http.html = "<html>new design</html>" }
        unchanged(SyncError.FORMAT) { http.html = "<img src='${FakeAlbum.url(77)}'>" }
        unchanged(SyncError.FORMAT) { http.html = FakeAlbum.html(FakeAlbum.data(emptyList(), null, 0)) }
        http.html = null
        http.offline = true
        assertNotNull(sync())
        assertEquals(40, repo.stats().ready)
        assertEquals(ok, prefs.lastSyncOk)
        http.offline = false
        assertNull(sync())
        assertEquals("", prefs.lastSyncError)
        assertEquals(time, prefs.lastSyncOk)
    }

    @Test fun `a partial answer adds but does not remove`() {
        http.items = (20 until 60).toList()
        http.failPageAt = 2
        assertEquals(SyncError.PARTIAL, sync())
        assertEquals(50, repo.stats().total)
    }

    @Test fun `a sudden big removal needs a second look`() {
        http.items = listOf(1, 2, 3)
        assertEquals(SyncError.BIG_REMOVAL, sync())
        assertEquals(40, repo.stats().ready)
        time += 60_000
        assertEquals("too soon", SyncError.BIG_REMOVAL, sync())
        time += SyncEngine.CONFIRM_REMOVAL_AFTER_MS
        assertNull(sync())
        assertEquals(3, repo.stats().total)
        assertEquals(3, files())
    }

    @Test fun `the user can confirm a big removal at once`() {
        http.items = listOf(1, 2, 3)
        sync()
        assertNull(sync(byUser = true))
        assertEquals(3, repo.stats().total)
    }

    @Test fun `a big removal that was a glitch is forgotten`() {
        http.items = listOf(1); sync()
        http.items = (0 until 40).toList(); assertNull(sync())
        assertEquals("", prefs.pendingRemoval)
    }

    @Test fun `broken downloads are never kept`() {
        http.items = (0 until 41).toList()
        body = { 9999L to image }
        sync()
        assertEquals(40, repo.stats().ready)
        body = { -1L to "<html>error</html>".toByteArray() }
        sync()
        assertEquals(40, files())
        body = { throw IOException("cut") }
        sync()
        assertEquals(40, repo.stats().ready)
        body = { image.size.toLong() to image }
        assertNull(sync())
        assertEquals(41, repo.stats().ready)
    }

    @Test fun `everything survives a restart`() {
        repo.next(emptySet())
        repo.setHidden(listOf(FakeAlbum.id(7)), true)
        val shown = repo.all().count { it.shown }
        repo = PhotoRepository(app, Prefs(app))
        assertEquals(39, repo.stats().ready)
        assertEquals(1, repo.stats().hidden)
        assertEquals(shown, repo.all().count { it.shown })
        engine = newEngine(); sync()
        assertTrue(repo.get(FakeAlbum.id(7))!!.hidden)
    }

    @Test fun `the space limit rotates photos that were shown`() {
        // Pretend photos are large: 1 MB each against a limit of 20 MB.
        body = { val b = image + ByteArray(1 shl 20); b.size.toLong() to b }
        repo.all().forEach { repo.dropFile(it.id) }
        prefs.cacheMb = 20
        sync()
        val held = repo.stats().ready
        assertTrue("$held", held in 15..19)
        assertTrue(repo.stats().bytes <= 20L shl 20)

        val waiting = repo.all().filter { it.file == null }.map { it.id }.toSet()
        val seen = HashSet<String>()
        repeat(200) { i -> seen += repo.next(emptySet())!!.id; if (i % 3 == 0) { sync(); assertTrue(repo.stats().bytes <= 20L shl 20) } }
        assertTrue("every photo gets its turn", seen.containsAll(waiting))
        assertEquals(40, seen.size)
    }

    @Test fun `lowering the limit frees space`() {
        body = { val b = image + ByteArray(1 shl 20); b.size.toLong() to b }
        repo.all().forEach { repo.dropFile(it.id) }
        sync()
        assertEquals(40, repo.stats().ready)
        prefs.cacheMb = 10
        sync()
        assertTrue(repo.stats().bytes <= 10L shl 20)
        assertTrue(repo.stats().ready >= 5)
        assertEquals(repo.stats().ready, files())
    }

    @Test fun `a full tablet stops downloads and keeps what is there`() {
        http.items = (0 until 60).toList()
        free = 100L shl 20
        sync()
        assertEquals(60, repo.stats().total)
        assertTrue(repo.stats().ready <= 40)
    }

    @Test fun `a wrong link does not cost the current album`() {
        http.status = 404
        assertThrows(IOException::class.java) { runBlocking { engine.connect(Source(SourceType.GOOGLE, "https://photos.app.goo.gl/Other", "")) } }
        assertEquals(FakeAlbum.LINK, prefs.source!!.value)
        assertEquals(40, repo.stats().ready)
    }

    @Test fun `another album replaces the photos and files`() {
        http.items = (100 until 110).toList()
        runBlocking { engine.connect(Source(SourceType.GOOGLE, "https://photos.app.goo.gl/Other", "")) }
        sync()
        assertEquals(10, repo.stats().total)
        assertEquals(10, files())
    }

    @Test fun `files deleted from outside are fetched again`() {
        repo.dir.listFiles()!!.take(5).forEach { it.delete() }
        assertNull(sync())
        assertEquals(40, files())
    }
}
