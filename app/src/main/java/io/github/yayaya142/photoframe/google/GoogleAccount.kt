package io.github.yayaya142.photoframe.google

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What Google answered, for the cases the user can do something about. */
class AccountException(val reason: Reason) : IOException(reason.name) {
    enum class Reason { NOT_APPROVED, SIGN_IN_AGAIN, DENIED, TIMED_OUT, WRONG_CLIENT, NO_ALBUMS }
}

/** Minimal HTTP seam for Google's JSON interfaces. */
fun interface JsonHttp {
    /** Returns status and body. [body] is sent as a form when it has no brace in front, else as JSON. */
    fun call(method: String, url: String, body: String?, token: String?): Pair<Int, String>
}

/** What the user enters on the phone to sign in, and where. */
data class SignInCode(val code: String, val address: String, val deviceCode: String, val intervalMs: Long, val validMs: Long)

data class FrameDevice(val id: String, val settingsUri: String, val ready: Boolean, val sources: List<Pair<String, String>>, val pollMs: Long)

/** The sign-in: encrypted, and apart from the settings so that it never moves to another device or a backup. */
class AccountStore(context: Context, private val vault: Vault = KeystoreVault) {
    private val raw = context.getSharedPreferences("google_account", Context.MODE_PRIVATE)
    private fun get(k: String) = raw.getString(k, null).orEmpty()
    private fun set(k: String, v: String) = raw.edit().putString(k, v).apply()
    private fun secret(k: String) = get(k).let { if (it.isEmpty()) "" else vault.open(it).orEmpty() }
    private fun setSecret(k: String, v: String) = set(k, if (v.isEmpty()) "" else vault.lock(v))

    var clientId get() = get("clientId"); set(v) = set("clientId", v)
    var clientSecret get() = secret("clientSecret"); set(v) = setSecret("clientSecret", v)
    var refreshToken get() = secret("refresh"); set(v) = setSecret("refresh", v)
    var accessToken get() = secret("access"); set(v) = setSecret("access", v)
    var accessUntil get() = raw.getLong("accessUntil", 0); set(v) = raw.edit().putLong("accessUntil", v).apply()
    var deviceId get() = get("device"); set(v) = set("device", v)
    /** Names this frame before Google gives it an id, so that a repeated request never makes a second one. */
    var requestId get() = get("request"); set(v) = set("request", v)
    /** Google allows a number of list requests per day, so a large album is read less often. */
    var lastListRequests get() = raw.getInt("listRequests", 0); set(v) = raw.edit().putInt("listRequests", v).apply()

    val hasClient get() = clientId.isNotEmpty()
    val signedIn get() = refreshToken.isNotEmpty()
    fun signOut() = raw.edit().remove("refresh").remove("access").remove("accessUntil").remove("device").remove("request").remove("listRequests").apply()
}

/**
 * Google Photos Ambient API, written against Google's own documents:
 * https://developers.google.com/photos/ambient, https://developers.google.com/identity/protocols/oauth2/limited-input-device
 * and https://photosambient.googleapis.com/$discovery/rest?version=v1. The user signs in once and chooses albums inside Google Photos, and
 * photos that are added there later arrive by themselves. Google opens it per project, so the
 * client id comes from the user and is not part of the app.
 */
class AccountClient(
    private val store: AccountStore,
    private val http: JsonHttp = PlainJsonHttp,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Reads the file that Google Cloud offers for download with a new client id. */
    fun useClientFile(text: String): Boolean {
        val json = try { JSONObject(text) } catch (_: JSONException) { return false }
        val client = json.optJSONObject("installed") ?: return false
        val id = client.optString("client_id")
        if (!id.endsWith(".apps.googleusercontent.com")) return false
        if (id != store.clientId) store.signOut()
        store.clientId = id
        store.clientSecret = client.optString("client_secret")
        return true
    }

    /** @param name with it Google goes on to the choice of albums by itself, so one scan does everything. */
    fun startSignIn(name: String): SignInCode {
        store.requestId = UUID.randomUUID().toString()
        val state = JSONObject().put("requestId", store.requestId).put("displayName", name).toString()
        val (status, body) = http.call("POST", "$OAUTH/device/code", form("client_id" to store.clientId, "scope" to SCOPE, "state" to state), null)
        val json = parse(body)
        if (status != 200) throw when (json.optString("error")) {
            "invalid_client", "unauthorized_client", "invalid_scope" -> AccountException(AccountException.Reason.WRONG_CLIENT)
            else -> AlbumUnavailableException(status)
        }
        return SignInCode(
            json.getString("user_code"), googleAddress(json.getString("verification_url")),
            json.getString("device_code"), json.optLong("interval", 5) * 1000, json.optLong("expires_in", 1800) * 1000,
        )
    }

    suspend fun awaitSignIn(code: SignInCode) {
        var interval = code.intervalMs
        val end = now() + code.validMs
        while (now() < end) {
            delay(interval)
            val (status, body) = try {
                http.call("POST", "$OAUTH/token", form(
                    "client_id" to store.clientId, "client_secret" to store.clientSecret, "device_code" to code.deviceCode,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                ), null)
            } catch (_: IOException) { continue } // The connection may come back while the user is still busy.
            val json = parse(body)
            if (status == 200) { keep(json); return }
            when (json.optString("error")) {
                "authorization_pending" -> Unit
                "slow_down" -> interval += 5_000
                "access_denied" -> throw AccountException(AccountException.Reason.DENIED)
                "expired_token", "invalid_grant" -> throw AccountException(AccountException.Reason.TIMED_OUT)
                "invalid_client", "unauthorized_client" -> throw AccountException(AccountException.Reason.WRONG_CLIENT)
                else -> if (status < 500 && status != 429) throw AlbumUnavailableException(status)
            }
        }
        throw AccountException(AccountException.Reason.TIMED_OUT)
    }

    private fun keep(json: JSONObject) {
        json.optString("refresh_token").let { if (it.isNotEmpty()) store.refreshToken = it }
        store.accessToken = json.getString("access_token")
        store.accessUntil = now() + (json.optLong("expires_in", 3600) - 120) * 1000
    }

    /** A valid token for Google Photos, renewed when needed. */
    @Synchronized
    fun token(): String {
        if (store.accessToken.isNotEmpty() && now() < store.accessUntil) return store.accessToken
        if (!store.signedIn) throw AccountException(AccountException.Reason.SIGN_IN_AGAIN)
        val (status, body) = http.call("POST", "$OAUTH/token", form(
            "client_id" to store.clientId, "client_secret" to store.clientSecret, "refresh_token" to store.refreshToken, "grant_type" to "refresh_token",
        ), null)
        val json = parse(body)
        if (status == 200) { keep(json); return store.accessToken }
        throw if (json.optString("error") in setOf("invalid_grant", "invalid_client", "unauthorized_client")) AccountException(AccountException.Reason.SIGN_IN_AGAIN)
        else AlbumUnavailableException(status)
    }

    private fun api(method: String, path: String, body: String? = null): JSONObject {
        var (status, text) = http.call(method, "$API/$path", body, token())
        if (status == 401) { // Withdrawn before its time.
            store.accessUntil = 0
            http.call(method, "$API/$path", body, token()).let { status = it.first; text = it.second }
        }
        if (status == 200) return parse(text)
        val error = parse(text).optJSONObject("error")?.optString("status")
        throw when {
            status == 401 -> AccountException(AccountException.Reason.SIGN_IN_AGAIN)
            status == 403 -> AccountException(AccountException.Reason.NOT_APPROVED)
            error == "FAILED_PRECONDITION" -> AccountException(AccountException.Reason.NO_ALBUMS)
            else -> AlbumUnavailableException(status)
        }
    }

    /** This frame as the user's Google Photos account knows it; made on first use. */
    fun device(name: String): FrameDevice {
        if (store.deviceId.isNotEmpty()) try {
            return parseDevice(api("GET", "v1/devices/${enc(store.deviceId)}"))
        } catch (e: AlbumUnavailableException) {
            if (e.status != 404) throw e // The user removed the frame in Google Photos: make it again.
        }
        if (store.deviceId.isNotEmpty() || store.requestId.isEmpty()) { store.deviceId = ""; store.requestId = UUID.randomUUID().toString() }
        return try {
            create(name)
        } catch (e: AlbumUnavailableException) {
            if (e.status != 409) throw e
            // Made before, but the answer was lost: Google's advice is to remove it and make it again.
            api("DELETE", "v1/devices/${enc(store.requestId)}")
            store.requestId = UUID.randomUUID().toString()
            create(name)
        }.also { store.deviceId = it.id }
    }

    private fun create(name: String) = parseDevice(api("POST", "v1/devices?requestId=${store.requestId}", JSONObject().put("displayName", name).toString()))

    /** Removes the frame from the user's Google account and withdraws the permission. The sign-in is forgotten even offline. */
    fun disconnect() {
        val token = store.refreshToken
        try {
            if (store.deviceId.isNotEmpty()) runCatching { api("DELETE", "v1/devices/${enc(store.deviceId)}") }
            if (token.isNotEmpty()) runCatching { http.call("POST", "$OAUTH/revoke", form("token" to token), null) }
        } finally {
            store.signOut()
        }
    }

    /** Addresses that are shown to the user or opened have to be Google's own. */
    private fun googleAddress(address: String): String {
        val uri = runCatching { java.net.URI(address) }.getOrNull()
        val host = uri?.host.orEmpty()
        if (uri?.scheme != "https" || !(host == "google.com" || host.endsWith(".google.com") || host == "photos.app.goo.gl")) throw IOException("Unexpected address")
        return address
    }

    suspend fun awaitAlbums(name: String): FrameDevice {
        val end = now() + WAIT_FOR_ALBUMS_MS
        while (now() < end) {
            val device = try { device(name) } catch (e: AccountException) { throw e } catch (_: IOException) { null }
            if (device?.ready == true) return device
            delay(device?.pollMs ?: 5_000)
        }
        throw AccountException(AccountException.Reason.TIMED_OUT)
    }

    private fun parseDevice(json: JSONObject): FrameDevice {
        val sources = json.optJSONArray("mediaSources").objects().map { it.getString("id") to it.optString("displayName") }
        val poll = json.optJSONObject("pollingConfig")?.optString("pollInterval")?.removeSuffix("s")?.toDoubleOrNull() ?: 5.0
        return FrameDevice(json.getString("id"), googleAddress(json.getString("settingsUri")), json.optBoolean("mediaSourcesSet"), sources, (poll * 1000).toLong().coerceIn(2_000, 60_000))
    }

    /** Everything in the chosen albums. Incomplete when any page is missing, so nothing is removed then. */
    suspend fun fetch(name: String, onProgress: (Int) -> Unit = {}): AlbumSnapshot {
        val device = device(name)
        if (!device.ready || device.sources.isEmpty()) throw AccountException(AccountException.Reason.NO_ALBUMS)
        val photos = LinkedHashMap<String, RemotePhoto>()
        val ids = HashSet<String>()
        var requests = 0
        var videos = 0
        var complete = true
        try {
            for ((source, _) in device.sources) {
                var page = ""
                val used = HashSet<String>()
                do {
                    currentCoroutineContext().ensureActive()
                    if (requests >= MAX_REQUESTS) { complete = false; break }
                    requests++
                    val json = try {
                        api("GET", "v1/mediaItems?deviceId=${enc(device.id)}&mediaSourceId=${enc(source)}&pageSize=100" + if (page.isEmpty()) "" else "&pageToken=${enc(page)}")
                    } catch (e: AccountException) {
                        throw e
                    } catch (e: IOException) {
                        if (photos.isEmpty()) throw e
                        complete = false
                        break
                    }
                    for (item in json.optJSONArray("mediaItems").objects()) {
                        val id = item.optString("id").ifEmpty { continue }
                        if (!ids.add(id)) continue
                        val photo = parsePhoto(id, item)
                        if (photo == null) videos++ else photos[id] = photo
                    }
                    onProgress(photos.size)
                    page = json.optString("nextPageToken")
                } while (page.isNotEmpty() && used.add(page))
            }
        } finally {
            store.lastListRequests = requests
        }
        return AlbumSnapshot(device.sources.joinToString(", ") { it.second }.take(80).ifEmpty { null }, photos.values.toList(), ids.size, videos, null, complete, false)
    }

    private fun parsePhoto(id: String, item: JSONObject): RemotePhoto? {
        val file = item.optJSONObject("mediaFile") ?: return null
        val url = file.optString("baseUrl")
        if (!file.optString("mimeType", "image/").startsWith("image/") || !url.startsWith("https:")) return null
        val size = file.optJSONObject("mediaFileMetadata")
        val time = runCatching { Instant.parse(item.optString("createTime")).toEpochMilli() }.getOrDefault(0)
        return RemotePhoto(id, url, size?.optInt("width") ?: 0, size?.optInt("height") ?: 0, time, null)
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun parse(text: String) = try { JSONObject(text) } catch (_: JSONException) { JSONObject() }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun form(vararg p: Pair<String, String>) = p.joinToString("&") { "${it.first}=${enc(it.second)}" }

    companion object {
        private const val OAUTH = "https://oauth2.googleapis.com"
        private const val API = "https://photosambient.googleapis.com"
        private const val SCOPE = "https://www.googleapis.com/auth/photosambient.mediaitems"
        private const val WAIT_FOR_ALBUMS_MS = 20 * 60_000L
        /** Google allows 240 a day for one frame. */
        const val REQUESTS_A_DAY = 200
        private const val MAX_REQUESTS = 180
    }
}

object PlainJsonHttp : JsonHttp {
    override fun call(method: String, url: String, body: String?, token: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.useCaches = false
            c.instanceFollowRedirects = false
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", if (body.startsWith("{")) "application/json; charset=UTF-8" else "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = c.responseCode
            return status to (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        } finally {
            c.disconnect()
        }
    }
}
