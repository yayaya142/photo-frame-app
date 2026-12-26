package io.github.yayaya142.photoframe.google

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** The whole album as far as it could be read. */
data class AlbumSnapshot(
    val title: String?,
    val photos: List<RemotePhoto>,
    val itemCount: Int,
    val videoCount: Int,
    val reportedCount: Int?,
    /** True only when every page was read and the number of items matches what Google reports. */
    val complete: Boolean,
    val scraped: Boolean,
)

/** Reasons the user can act on; anything else is a plain [IOException]. */
class AlbumUnavailableException(val status: Int) : IOException("HTTP $status")
class NotAlbumLinkException : IOException("Not a shared album link")

/** Minimal HTTP seam, so paging and sync can be tested without a network. */
interface Http {
    /** Follows redirects inside Google Photos. Returns the final address and the body. */
    fun get(url: String): Pair<String, String>
    fun postForm(url: String, field: String, value: String): String
}

class AlbumClient(private val http: Http = GoogleHttp, private val retryDelayMs: Long = 1500) {

    suspend fun fetch(link: String, onProgress: (Int) -> Unit = {}): AlbumSnapshot {
        val url = AlbumLink.extract(link) ?: throw NotAlbumLinkException()
        val (finalUrl, html) = retrying { http.get(url) }
        val first = AlbumParser.parsePage(html)
        val photos = LinkedHashMap<String, RemotePhoto>()
        val ids = HashSet<String>()
        var videos = first.videoCount
        first.photos.forEach { photos.putIfAbsent(it.id, it) }
        ids += first.allIds
        onProgress(photos.size)

        // Both values are also part of the address, in case they move inside the page.
        val albumId = first.albumId ?: AlbumLink.albumId(finalUrl)
        val key = first.shareKey ?: AlbumLink.shareKey(finalUrl)
        val usedTokens = HashSet<String>()
        var token = first.nextToken
        var reachedEnd = !first.scraped
        while (token != null) {
            currentCoroutineContext().ensureActive()
            if (albumId == null || !usedTokens.add(token) || usedTokens.size > MAX_PAGES) {
                reachedEnd = false
                break
            }
            val request = AlbumParser.continuationRequest(albumId, token, key)
            val page = try {
                retrying { AlbumParser.parseContinuation(http.postForm(CONTINUE_URL, "f.req", request)) }
            } catch (e: IOException) {
                reachedEnd = false
                break
            } catch (e: AlbumFormatException) {
                reachedEnd = false
                break
            }
            page.photos.forEach { photos.putIfAbsent(it.id, it) }
            ids += page.allIds
            videos += page.videoCount
            token = page.nextToken
            onProgress(photos.size)
        }
        val complete = reachedEnd && (first.reportedCount == null || ids.size >= first.reportedCount)
        return AlbumSnapshot(
            first.title, photos.values.toList(), ids.size, videos, first.reportedCount, complete, first.scraped,
        )
    }

    private suspend fun <T> retrying(block: () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: AlbumUnavailableException) {
                // 4xx will not fix itself, except for rate limiting.
                if (e.status in 400..499 && e.status != 429 || ++attempt >= ATTEMPTS) throw e
            } catch (e: NotAlbumLinkException) {
                throw e
            } catch (e: IOException) {
                if (++attempt >= ATTEMPTS) throw e
            }
            delay(retryDelayMs shl (attempt - 1))
        }
    }

    private companion object {
        const val ATTEMPTS = 3
        const val MAX_PAGES = 400
        const val CONTINUE_URL =
            "https://photos.google.com/_/PhotosUi/data/batchexecute?rpcids=${AlbumParser.RPC_ID}"
    }
}

object AlbumLink {
    private val link = Regex(
        """https?://(?:photos\.app\.goo\.gl/[A-Za-z0-9_-]+|goo\.gl/photos/[A-Za-z0-9_-]+|""" +
            """photos\.google\.com/(?:u/\d+/)?share/[A-Za-z0-9_-]+(?:\?key=[A-Za-z0-9_-]+)?)""",
        RegexOption.IGNORE_CASE,
    )
    private val privateLink = Regex("""https?://photos\.google\.com/(?:u/\d+/)?(?:album|photo|albums|sharing)\b""", RegexOption.IGNORE_CASE)

    /** Finds a shared-album link in any text, such as what Google Photos passes to "Share". */
    fun extract(text: String): String? =
        link.find(text)?.value?.replaceFirst("http://", "https://", ignoreCase = true)

    /** A link copied from the address bar of one's own library: only its owner can open it. */
    fun isPrivateLink(text: String) = extract(text) == null && privateLink.containsMatchIn(text)

    fun albumId(url: String): String? = Regex("""/share/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
    fun shareKey(url: String): String? = Regex("""[?&]key=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
}

object GoogleHttp : Http {
    private val pageHosts = setOf("photos.app.goo.gl", "goo.gl", "photos.google.com")
    private const val AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val MAX_BODY = 24 * 1024 * 1024

    override fun get(url: String): Pair<String, String> {
        var current = URL(url)
        repeat(8) {
            if (current.protocol != "https" || current.host !in pageHosts) throw NotAlbumLinkException()
            val c = open(current)
            try {
                val status = c.responseCode
                if (status in 300..399) {
                    current = URL(current, c.getHeaderField("Location") ?: throw IOException("Redirect without target"))
                } else {
                    if (status != 200) throw AlbumUnavailableException(status)
                    return current.toString() to readText(c)
                }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    override fun postForm(url: String, field: String, value: String): String {
        val c = open(URL(url))
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            c.outputStream.use { it.write("$field=${URLEncoder.encode(value, "UTF-8")}".toByteArray()) }
            if (c.responseCode != 200) throw AlbumUnavailableException(c.responseCode)
            return readText(c)
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        instanceFollowRedirects = false
        useCaches = false
        setRequestProperty("User-Agent", AGENT)
        setRequestProperty("Accept-Language", "en")
        // Skips the cookie-consent page that Google shows to new visitors in some countries.
        setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+")
    }

    private fun readText(c: HttpURLConnection): String = c.inputStream.use { it.readLimited(MAX_BODY) }.toString(Charsets.UTF_8)

    private fun InputStream.readLimited(max: Int): ByteArray {
        val out = ByteArrayOutputStream(1 shl 20)
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > max) throw IOException("Answer is too large")
        }
    }
}
