package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.google.JsonHttp
import org.json.JSONArray
import org.json.JSONObject

/** Google's sign-in and Ambient API, as its public description defines them. */
class FakeAccount : JsonHttp {
    var approved = true
    var signedIn = false
    var chosen = false
    var revoked = false
    var albums = linkedMapOf("a" to (0 until 5).toList(), "b" to (3 until 8).toList())
    var failPage = -1
    var pageSize = 2
    var tokenCount = 0
    var lists = 0
    var deviceGone = false
    var state = ""
    var duplicate = false
    val calls = ArrayList<String>()

    @Synchronized
    override fun call(method: String, url: String, body: String?, token: String?): Pair<Int, String> {
        calls += "$method $url"
        val address = java.net.URI(url)
        val query = (body.takeIf { it != null && !it.startsWith("{") } ?: address.rawQuery).orEmpty().split("&").filter { "=" in it }
            .associate { it.substringBefore("=") to java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8") }
        if (address.host == "oauth2.googleapis.com") {
            check(token == null)
            if (address.path == "/revoke") { revoked = true; return 200 to "{}" }
            if (address.path == "/device/code") { state = query["state"].orEmpty(); return 200 to """{"device_code":"dev","user_code":"ABCD-EFGH","verification_url":"https://www.google.com/device","expires_in":1800,"interval":1}""" }
            if (revoked) return 400 to """{"error":"invalid_grant"}"""
            if (query["grant_type"]!!.endsWith("device_code") && !signedIn) return 428 to """{"error":"authorization_pending"}"""
            return 200 to """{"access_token":"token${++tokenCount}","refresh_token":"refresh","expires_in":3600}"""
        }
        check(address.host == "photosambient.googleapis.com")
        if (token != "token$tokenCount") return 401 to "{}"
        if (!approved) return 403 to """{"error":{"status":"PERMISSION_DENIED"}}"""
        if (address.path.startsWith("/v1/devices")) {
            if (method == "GET" && deviceGone) return 404.also { deviceGone = false } to "{}"
            if (method == "DELETE") return 200 to "{}"
            if (method == "POST" && duplicate) return 409.also { duplicate = false } to """{"error":{"status":"ALREADY_EXISTS"}}"""
            val sources = JSONArray(if (chosen) albums.keys.map { JSONObject().put("id", it).put("displayName", "Album $it") } else emptyList<Any>())
            return 200 to JSONObject().put("id", "frame1").put("settingsUri", "https://photos.google.com/frame/x").put("mediaSourcesSet", chosen)
                .put("mediaSources", sources).put("pollingConfig", JSONObject().put("pollInterval", "2s")).toString()
        }
        if (!chosen) return 400 to """{"error":{"status":"FAILED_PRECONDITION"}}"""
        val page = query["pageToken"]?.toInt() ?: 0
        if (++lists == failPage) return 500 to "{}"
        val all = albums.getValue(query.getValue("mediaSourceId"))
        val items = all.drop(page * pageSize).take(pageSize).map { i ->
            JSONObject().put("id", "photo$i").put("createTime", "2020-05-0${i % 9 + 1}T10:00:00Z").put("mediaFile", JSONObject()
                .put("baseUrl", FakeAlbum.url(i)).put("mimeType", if (i == 7) "video/mp4" else "image/jpeg")
                .put("mediaFileMetadata", JSONObject().put("width", 4000).put("height", 3000)))
        }
        return 200 to JSONObject().put("mediaItems", JSONArray(items)).apply { if ((page + 1) * pageSize < all.size) put("nextPageToken", "${page + 1}") }.toString()
    }
}
