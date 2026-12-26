package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.google.AlbumUnavailableException
import io.github.yayaya142.photoframe.google.NotAlbumLinkException
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AlbumClientTest {
    private fun fetch(http: FakeHttp) = runBlocking { AlbumClient(http, 0).fetch(FakeAlbum.LINK) }

    @Test fun `thousands of photos over many pages`() {
        val album = fetch(FakeHttp(4321).apply { videos = setOf(3, 700, 4320) })
        assertTrue(album.complete)
        assertEquals(4318, album.photos.size)
        assertEquals(4318, album.photos.map { it.id }.toSet().size)
        assertEquals(4321, album.itemCount)
        assertEquals(3, album.videoCount)
    }

    @Test fun `album that ends exactly at a page border`() {
        assertTrue(fetch(FakeHttp(600)).complete)
        assertTrue(fetch(FakeHttp(1)).complete)
    }

    @Test fun `a short hiccup is retried`() {
        val album = fetch(FakeHttp(1000).apply { failPageAt = 2; failures = 2 })
        assertTrue(album.complete)
        assertEquals(1000, album.photos.size)
    }

    @Test fun `a lost page makes the result partial`() {
        val album = fetch(FakeHttp(1000).apply { failPageAt = 2 })
        assertFalse(album.complete)
        assertEquals(600, album.photos.size)
    }

    @Test fun `a token that repeats does not loop forever`() {
        val http = FakeHttp(1000).apply { repeatToken = true }
        assertFalse(fetch(http).complete)
        assertTrue(http.requests < 6)
    }

    @Test fun `fewer items than reported is partial`() = assertFalse(fetch(FakeHttp(50).apply { reported = 51 }).complete)

    @Test fun errors() {
        assertEquals(404, assertThrows(AlbumUnavailableException::class.java) { fetch(FakeHttp(5).apply { status = 404 }) }.status)
        assertThrows(IOException::class.java) { fetch(FakeHttp(5).apply { offline = true }) }
        assertThrows(NotAlbumLinkException::class.java) { runBlocking { AlbumClient(FakeHttp(1), 0).fetch("https://example.com") } }
    }
}
