package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.google.AlbumFormatException
import io.github.yayaya142.photoframe.google.AlbumLink
import io.github.yayaya142.photoframe.google.AlbumParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AlbumParserTest {
    private val items = (0 until 12).map { FakeAlbum.item(it, video = it == 5) }
    private val data = FakeAlbum.data(items, "next-token", 40)

    private fun check(wrap: (String) -> String) {
        val page = AlbumParser.parsePage(FakeAlbum.html(data, wrap))
        assertEquals(11, page.photos.size)
        assertEquals(12, page.allIds.size)
        assertEquals(1, page.videoCount)
        assertEquals("next-token", page.nextToken)
        assertEquals(FakeAlbum.ID, page.albumId)
        assertEquals(FakeAlbum.KEY, page.shareKey)
        assertEquals("Family “album”; [x] });", page.title)
        assertEquals(40, page.reportedCount)
        assertFalse(page.scraped)
        val first = page.photos[1]
        assertEquals(FakeAlbum.id(1), first.id)
        assertEquals(FakeAlbum.url(1), first.url)
        assertEquals(4000, first.width)
        assertEquals(1_500_086_400_000L, first.takenAt)
        assertEquals(7_200_000, first.tzOffsetMs)
    }

    @Test fun `format of 2023`() = check(FakeAlbum::wrap2023)
    @Test fun `format of August 2020`() = check(FakeAlbum::wrapAug2020)
    @Test fun `format of June 2020`() = check(FakeAlbum::wrapJun2020)
    @Test fun `strict json wrapper`() = check(FakeAlbum::wrapJson)
    @Test fun `another callback key`() = check(FakeAlbum::wrapOtherKey)
    @Test fun `unknown wrapper`() = check(FakeAlbum::wrapUnknown)
    @Test fun `data nested deeper`() = check(FakeAlbum::wrapNested)

    @Test fun `only addresses are left`() {
        val html = "<img src=\"${FakeAlbum.url(1)}=w200\"><img src=\"${FakeAlbum.url(1)}=w900\"><img src='${FakeAlbum.url(2)}'>" +
            "<img src=\"https://lh3.googleusercontent.com/a/${"avatar".padEnd(70, 'a')}\">"
        val page = AlbumParser.parsePage(html)
        assertTrue(page.scraped)
        assertEquals(2, page.photos.size)
    }

    @Test fun `pages without photos are an error, not an empty album`() {
        assertThrows(AlbumFormatException::class.java) { AlbumParser.parsePage("<html>Sign in</html>") }
        assertThrows(AlbumFormatException::class.java) { AlbumParser.parsePage("") }
        val empty = FakeAlbum.html(FakeAlbum.data(emptyList(), null, 0))
        assertThrows(AlbumFormatException::class.java) { AlbumParser.parsePage(empty) }
    }

    @Test fun `a page cut in the middle does not crash`() {
        val html = FakeAlbum.html(data)
        for (part in 1..9) runCatching { AlbumParser.parsePage(html.take(html.length * part / 10)) }
            .onSuccess { assertTrue(it.scraped) }.onFailure { assertTrue(it is AlbumFormatException) }
    }

    @Test fun `broken items are skipped`() {
        val odd = items + listOf(org.json.JSONArray().put("only-id"), org.json.JSONArray().put(5))
        val page = AlbumParser.parsePage(FakeAlbum.html(FakeAlbum.data(odd, null, 13)))
        assertEquals(11, page.photos.size)
        assertEquals(13, page.allIds.size)
        assertNull(page.nextToken)
    }

    @Test fun continuation() {
        val page = AlbumParser.parseContinuation(FakeAlbum.continuation(items, "t2", 40))
        assertEquals(11, page.photos.size)
        assertEquals("t2", page.nextToken)
        val last = AlbumParser.parseContinuation(FakeAlbum.continuation(emptyList(), null, 40))
        assertEquals(0, last.photos.size)
        assertNull(last.nextToken)
        assertThrows(AlbumFormatException::class.java) { AlbumParser.parseContinuation(")]}'\n\n[[\"er\",null,500]]") }
    }

    @Test fun links() {
        val link = "https://photos.app.goo.gl/AbCd_12-3"
        assertEquals(link, AlbumLink.extract("Look at my album!\n$link\nSent from my phone"))
        assertEquals(link, AlbumLink.extract("http://photos.app.goo.gl/AbCd_12-3."))
        assertEquals("https://photos.google.com/share/AF1Qip-x?key=Zz_9", AlbumLink.extract("https://photos.google.com/share/AF1Qip-x?key=Zz_9&hl=en"))
        assertEquals("https://photos.google.com/u/1/share/AF1Q?key=a", AlbumLink.extract("https://photos.google.com/u/1/share/AF1Q?key=a"))
        for (bad in listOf("", "photos", "https://example.com/photos.app.goo.gl", "https://evil.com/share/x")) assertNull(AlbumLink.extract(bad))
        assertTrue(AlbumLink.isPrivateLink("https://photos.google.com/u/0/album/AF1Qip"))
        assertTrue(AlbumLink.isPrivateLink("https://photos.google.com/album/AF1Qip"))
        assertFalse(AlbumLink.isPrivateLink(link))
    }
}
