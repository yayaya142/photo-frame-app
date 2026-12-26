package io.github.yayaya142.photoframe.google

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** One photo of a shared album, as listed by Google. */
data class RemotePhoto(
    val id: String,
    /** Base image address, without a size suffix. */
    val url: String,
    val width: Int,
    val height: Int,
    /** UTC milliseconds, 0 when unknown. */
    val takenAt: Long,
    /** Offset of the place where the photo was taken, null when unknown. */
    val tzOffsetMs: Int?,
)

/** One page of an album: the shared page itself, or one continuation answer. */
data class AlbumPage(
    val albumId: String?,
    val shareKey: String?,
    val title: String?,
    /** Number of items (photos and videos) Google says the album holds. */
    val reportedCount: Int?,
    val photos: List<RemotePhoto>,
    /** Ids of every item on the page, videos and unreadable items included. */
    val allIds: List<String>,
    val videoCount: Int,
    val nextToken: String?,
    /** True when only addresses could be scraped: never proof of what the album holds. */
    val scraped: Boolean = false,
)

class AlbumFormatException(message: String) : Exception(message)

/**
 * The only file that knows what Google's (unofficial) shared-album page looks like.
 *
 * The data is JSON inside `AF_initDataCallback({... data: [...] ...})`. The wrapper around it has
 * changed several times while the inner arrays stayed the same, so parsing goes from strict to lax:
 *  1. the callback whose key is `ds:1`;
 *  2. any other callback that contains something shaped like an album;
 *  3. any array around a photo address, whatever wraps it;
 *  4. bare image addresses. The result is marked [AlbumPage.scraped] and is never used for removals.
 *
 * If Google changes the page: save its HTML, add a sample to AlbumParserTest, and fix it here.
 */
object AlbumParser {
    const val RPC_ID = "snAcKc"
    private const val VIDEO_FIELD = "76647426"
    private const val MAX_DEPTH = 7
    private const val MAX_ENCLOSING = 24

    private val callback = Regex("""AF_initDataCallback\s*\(""")
    private val dsOne = Regex("""["']?key["']?\s*:\s*["']ds:1["']""")
    private val dataStart = Regex("""["']?data["']?\s*:\s*(?:function\s*\(\s*\)\s*\{\s*return\s*|\(\s*\)\s*=>\s*\(?\s*)?(?=\[)""")
    private val imageStart = Regex("""\[\s*"https:\\?/\\?/lh\d""")
    private val imageUrl = Regex("""^https://lh\d+\.googleusercontent\.com/[A-Za-z0-9_/\-]+$""")
    private val bareUrl = Regex("""https://lh\d+\.googleusercontent\.com/(?:pw/)?[A-Za-z0-9_\-]{60,}""")
    private val ogTitle = Regex("""<meta\s+property="og:title"\s+content="([^"]*)"""")

    fun parsePage(html: String): AlbumPage {
        val starts = callback.findAll(html).map { it.range.last + 1 }.toList()
        val blocks = starts.mapIndexed { i, start -> start to (starts.getOrNull(i + 1) ?: html.length) }
        val (primary, others) = blocks.partition { (start, end) ->
            // Only the head of the block is the wrapper; the rest is data that may quote anything.
            dsOne.containsMatchIn(html.substring(start, minOf(end, start + 300)))
        }
        for ((start, end) in primary + others) {
            val data = dataStart.find(html.substring(start, end)) ?: continue
            readArray(html, start + data.range.last + 1)?.let(::findPage)?.let { return it }
        }
        // The wrapper changed: start at a photo and try every array that may enclose it.
        for (image in imageStart.findAll(html).take(4)) {
            var open = image.range.first
            for (level in 0 until MAX_ENCLOSING) {
                readArray(html, open)?.let(::findPage)?.let { return it }
                open = html.lastIndexOf('[', open - 1)
                if (open < 0) break
            }
        }
        return scrape(html)
    }

    /** Parses the answer of the continuation call. */
    fun parseContinuation(body: String): AlbumPage {
        var at = body.indexOf('[')
        while (at >= 0) {
            val envelope = readArray(body, at)
            if (envelope != null) {
                findPayload(envelope)?.let { payload ->
                    // An album that ends exactly at a page border answers with no items.
                    return findPage(payload) ?: AlbumPage(
                        null, null, null, null, emptyList(), emptyList(), 0,
                        (payload.opt(2) as? String)?.takeIf { it.isNotBlank() },
                    )
                }
            }
            at = body.indexOf("\n[", at + 1).let { if (it < 0) -1 else it + 1 }
        }
        throw AlbumFormatException("No album data in the continuation answer")
    }

    fun continuationRequest(albumId: String, token: String, shareKey: String?): String {
        val args = JSONArray().put(albumId).put(token).put(JSONObject.NULL).put(shareKey ?: JSONObject.NULL)
        val call = JSONArray().put(RPC_ID).put(args.toString()).put(JSONObject.NULL).put("generic")
        return JSONArray().put(JSONArray().put(call)).toString()
    }

    private fun findPayload(envelope: JSONArray): JSONArray? {
        for (i in 0 until envelope.length()) {
            val row = envelope.optJSONArray(i) ?: continue
            val hasId = (0 until minOf(row.length(), 3)).any { row.opt(it) == RPC_ID }
            if (!hasId) {
                findPayload(row)?.let { return it }
                continue
            }
            for (j in 0 until row.length()) {
                val text = row.opt(j) as? String ?: continue
                if (text.startsWith("[")) readArray(text, 0)?.let { return it }
            }
        }
        return null
    }

    private fun readArray(text: String, start: Int): JSONArray? = try {
        // JSONTokener stops at the end of the value, so whatever follows does not matter.
        JSONTokener(text.substring(start)).nextValue() as? JSONArray
    } catch (_: Exception) {
        null
    } catch (_: StackOverflowError) {
        null
    }

    /** Finds the array holding [.., items, token, albumInfo, ..], wherever it is nested. */
    private fun findPage(node: JSONArray, depth: Int = 0): AlbumPage? {
        for (i in 0 until node.length()) {
            val child = node.optJSONArray(i) ?: continue
            if (isItemList(child)) return readPage(node, i)
        }
        if (depth >= MAX_DEPTH) return null
        for (i in 0 until node.length()) {
            node.optJSONArray(i)?.let { findPage(it, depth + 1) }?.let { return it }
        }
        return null
    }

    private fun isItemList(list: JSONArray): Boolean {
        val sample = minOf(list.length(), 8)
        return sample > 0 && (0 until sample).any { i -> list.optJSONArray(i)?.let(::mediaOf) != null }
    }

    /** The [url, width, height] part of an item, or null when [row] is not an album item. */
    private fun mediaOf(row: JSONArray): JSONArray? {
        if ((row.opt(0) as? String).isNullOrEmpty()) return null
        for (i in 1 until minOf(row.length(), 5)) {
            val media = row.optJSONArray(i) ?: continue
            val url = media.opt(0) as? String ?: continue
            if (imageUrl.matches(url) && media.opt(1) is Number && media.opt(2) is Number) return media
        }
        return null
    }

    private fun readPage(page: JSONArray, itemsAt: Int): AlbumPage {
        val items = page.getJSONArray(itemsAt)
        val photos = ArrayList<RemotePhoto>(items.length())
        val ids = ArrayList<String>(items.length())
        var videos = 0
        for (i in 0 until items.length()) {
            val row = items.optJSONArray(i) ?: continue
            val id = (row.opt(0) as? String)?.takeIf { it.isNotEmpty() } ?: continue
            ids += id
            if (isVideo(row)) { videos++; continue }
            val media = mediaOf(row) ?: continue
            val taken = (row.opt(2) as? Number)?.toLong()?.takeIf { it in -5_000_000_000_000..10_000_000_000_000 } ?: 0L
            val offset = (row.opt(4) as? Number)?.toLong()?.takeIf { it in -50_400_000L..50_400_000L }?.toInt()
            photos += RemotePhoto(id, media.getString(0), media.optInt(1), media.optInt(2), taken, offset)
        }
        val token = (itemsAt + 1 until page.length()).firstNotNullOfOrNull { i ->
            (page.opt(i) as? String)?.takeIf { it.isNotBlank() }
        }
        val info = (itemsAt + 1 until page.length()).firstNotNullOfOrNull { i ->
            page.optJSONArray(i)?.takeIf { (it.opt(0) as? String)?.isNotEmpty() == true }
        }
        return AlbumPage(
            albumId = info?.opt(0) as? String,
            shareKey = (info?.opt(19) as? String)?.takeIf { it.isNotEmpty() },
            title = (info?.opt(1) as? String)?.takeIf { it.isNotBlank() },
            reportedCount = (info?.opt(21) as? Number)?.toInt()?.takeIf { it > 0 },
            photos = photos,
            allIds = ids,
            videoCount = videos,
            nextToken = token,
        )
    }

    private fun isVideo(row: JSONArray): Boolean =
        (3 until row.length()).any { row.optJSONObject(it)?.has(VIDEO_FIELD) == true }

    private fun scrape(html: String): AlbumPage {
        val urls = bareUrl.findAll(html.replace("\\/", "/")).map { it.value }.filterNot { "/a/" in it || "/a-/" in it }.distinct().toList()
        if (urls.isEmpty()) throw AlbumFormatException("No photos found in the page")
        val photos = urls.map { RemotePhoto(SCRAPED_ID + it.takeLast(48), it, 0, 0, 0, null) }
        val title = ogTitle.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        return AlbumPage(null, null, title, null, photos, photos.map { it.id }, 0, null, scraped = true)
    }

    const val SCRAPED_ID = "scraped:"
}
