package io.github.yayaya142.photoframe.update

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import io.github.yayaya142.photoframe.BuildConfig
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.Prefs
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Release(val version: String, val apkUrl: String, val sha256: String?)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Latest : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    data object Installing : UpdateState
    enum class Failed : UpdateState { NETWORK, VERIFY, INSTALL }
}

/** Updates straight from the public GitHub releases of this project. */
class Updater(private val context: Context, private val prefs: Prefs) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state
    private val busy get() = _state.value.let { it is UpdateState.Downloading || it == UpdateState.Installing || it == UpdateState.Checking }

    suspend fun check(quiet: Boolean = false) = withContext(Dispatchers.IO) {
        if (busy) return@withContext
        if (quiet && System.currentTimeMillis() - prefs.lastUpdateCheck in 0 until DAY) return@withContext
        if (!quiet) _state.value = UpdateState.Checking
        try {
            val c = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest").openConnection() as HttpURLConnection
            val release = try {
                c.connectTimeout = 15_000; c.readTimeout = 15_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                // 404: nothing was released yet.
                if (c.responseCode == 404) null
                else if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                else parse(c.inputStream.bufferedReader().use { it.readText() })
            } finally {
                c.disconnect()
            }
            prefs.lastUpdateCheck = System.currentTimeMillis()
            if (release != null && isNewer(release.version, BuildConfig.VERSION_NAME)) _state.value = UpdateState.Available(release)
            else if (!quiet) _state.value = UpdateState.Latest
        } catch (_: IOException) {
            if (!quiet) _state.value = UpdateState.Failed.NETWORK
        } catch (_: org.json.JSONException) {
            if (!quiet) _state.value = UpdateState.Failed.NETWORK
        }
    }

    suspend fun install(release: Release) = withContext(Dispatchers.IO) {
        if (busy) return@withContext
        _state.value = UpdateState.Downloading(0)
        val apk = File(context.cacheDir, "update.apk")
        try {
            download(release.apkUrl, apk)
            if (!verify(apk, release)) { _state.value = UpdateState.Failed.VERIFY; return@withContext }
            _state.value = UpdateState.Installing
            handOver(apk)
        } catch (_: IOException) {
            _state.value = UpdateState.Failed.NETWORK
        } catch (_: SecurityException) {
            _state.value = UpdateState.Failed.INSTALL
        } finally {
            apk.delete()
        }
    }

    internal fun finished(ok: Boolean) { _state.value = if (ok) UpdateState.Latest else UpdateState.Failed.INSTALL }

    private suspend fun download(url: String, to: File) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            c.inputStream.use { input ->
                to.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) _state.value = UpdateState.Downloading((done * 100 / total).toInt())
                    }
                    if (total > 0 && done != total) throw IOException("Download was cut off")
                }
            }
        } finally {
            c.disconnect()
        }
    }

    /** The right file, the same app, the same signing key, and really newer. */
    private fun verify(apk: File, release: Release): Boolean {
        if (release.sha256 != null) {
            val digest = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; digest.update(b, 0, n) } }
            if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) return false
        }
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val new = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        val old = pm.getPackageInfo(context.packageName, flags)
        return new.packageName == old.packageName && new.longVersionCode > old.longVersionCode && signers(new) == signers(old)
    }

    private fun signers(info: PackageInfo): Set<String>? =
        info.signingInfo?.apkContentsSigners?.mapTo(HashSet()) { it.toCharsString() }

    @SuppressLint("RequestInstallPackagesPolicy")
    private fun handOver(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("app", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val callback = PendingIntent.getBroadcast(
                context, id, Intent(context, InstallReceiver::class.java),
                // Android fills in the result, so the intent has to be mutable.
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
            )
            session.commit(callback.intentSender)
        }
    }

    companion object {
        private const val DAY = 24 * 60 * 60_000L

        fun parse(json: String): Release? {
            val o = JSONObject(json)
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (!a.optString("name").endsWith(".apk")) continue
                val url = a.getString("browser_download_url")
                if (!url.startsWith("https://github.com/${BuildConfig.UPDATE_REPO}/")) continue
                val sha = a.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
                return Release(o.getString("tag_name").removePrefix("v"), url, sha)
            }
            return null
        }

        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val a = parts(candidate)
            val b = parts(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
                if (d != 0) return d > 0
            }
            return false
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    @SuppressLint("UnsafeIntentLaunch") // Not exported: only the system's installer can send this.
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> context.app.updater.finished(true)
            else -> context.app.updater.finished(false)
        }
    }
}
