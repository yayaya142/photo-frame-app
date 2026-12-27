package io.github.yayaya142.photoframe.network

import android.content.Context
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.auth.NtlmAuthenticator
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import com.hierynomus.smbj.share.DiskShare
import io.github.yayaya142.photoframe.google.Vault
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit

class NetworkException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason { UNREACHABLE, DENIED, MISSING }
}

/** Where a shared folder is: "nas.local/Photos/Family", also as \\nas\Photos or smb://nas/Photos. */
data class NetworkAddress(val host: String, val port: Int, val share: String, val path: String) {
    val name get() = path.substringAfterLast('/').ifEmpty { share }
    override fun toString() = host + (if (port == PORT) "" else ":$port") + "/" + share + (if (path.isEmpty()) "" else "/$path")

    companion object {
        private const val PORT = 445
        private val server = Regex("""([A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?)(?::(\d{1,5}))?""")

        fun parse(text: String): NetworkAddress? {
            val plain = text.trim().replace('\\', '/')
            val parts = (if (plain.startsWith("smb://", true)) plain.drop(6) else plain).split('/').filter { it.isNotBlank() }
            // "." and ".." would leave the folder that was named.
            if (parts.size < 2 || parts.any { it == "." || it == ".." }) return null
            val (host, port) = server.matchEntire(parts[0])?.destructured ?: return null
            val number = if (port.isEmpty()) PORT else port.toInt()
            if (number !in 1..65535 || parts[0].endsWith(":")) return null
            return NetworkAddress(host, number, parts[1], parts.drop(2).joinToString("/"))
        }
    }
}

data class NetworkLogin(val address: String, val user: String, val password: String) {
    override fun toString() = "NetworkLogin" // Never in a log.
}

/** The password, encrypted, and apart from the settings so that it never moves to another device or a backup. */
class NetworkStore(context: Context, private val vault: Vault) {
    private val raw = context.getSharedPreferences("network_folder", Context.MODE_PRIVATE)
    var login: NetworkLogin?
        get() {
            val password = vault.open(raw.getString("password", null) ?: return null) ?: return null
            return NetworkLogin(raw.getString("address", "")!!, raw.getString("user", "")!!, password)
        }
        set(v) {
            if (v == null) raw.edit().clear().apply()
            else raw.edit().putString("address", v.address).putString("user", v.user).putString("password", vault.lock(v.password)).apply()
        }
}

data class NetworkFile(val path: String, val size: Long, val changedAt: Long)

class NetworkListing(val files: List<NetworkFile>, val complete: Boolean)

/** An open connection. Reading only: nothing here can change a file on the network. */
interface NetworkReader : Closeable {
    fun list(onProgress: (Int) -> Unit): NetworkListing
    fun read(path: String, to: OutputStream)
}

fun interface NetworkOpener {
    fun open(login: NetworkLogin): NetworkReader
}

/** SMB 2 and 3. Always signed, so nobody on the network can slip in other files; encrypted when the server can. */
object SmbOpener : NetworkOpener {
    private val config by lazy {
        SmbConfig.builder()
            .withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0, SMB2Dialect.SMB_2_1)
            .withSigningRequired(true)
            .withEncryptData(true)
            .withDfsEnabled(false)
            .withAuthenticators(NtlmAuthenticator.Factory())
            .withTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    override fun open(login: NetworkLogin): NetworkReader {
        val address = NetworkAddress.parse(login.address) ?: throw NetworkException(NetworkException.Reason.MISSING)
        val client = SMBClient(config)
        try {
            return translated {
                val domain = login.user.substringBefore('\\', "").ifEmpty { null }
                val context = AuthenticationContext(login.user.substringAfter('\\'), login.password.toCharArray(), domain)
                val share = client.connect(address.host, address.port).authenticate(context).connectShare(address.share)
                SmbReader(client, share as? DiskShare ?: throw NetworkException(NetworkException.Reason.MISSING), address.path)
            }
        } catch (e: IOException) {
            runCatching { client.close() }
            throw e
        }
    }

    /** The library throws unchecked exceptions; the app wants to know what the user can do about it. */
    internal fun <T> translated(block: () -> T): T = try {
        block()
    } catch (e: NetworkException) {
        throw e
    } catch (e: Exception) {
        val causes = generateSequence(e as Throwable) { it.cause }.take(10).toList()
        val status = causes.firstNotNullOfOrNull { (it as? SMBApiException)?.status }
        throw NetworkException(
            when {
                status in denied || causes.any { it is SMB2GuestSigningRequiredException } -> NetworkException.Reason.DENIED
                status in missing -> NetworkException.Reason.MISSING
                else -> NetworkException.Reason.UNREACHABLE
            },
            e,
        )
    }

    internal val denied = setOf(
        NtStatus.STATUS_ACCESS_DENIED, NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_PASSWORD_EXPIRED,
        NtStatus.STATUS_ACCOUNT_DISABLED, NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED,
    )
    private val missing = setOf(
        NtStatus.STATUS_BAD_NETWORK_NAME, NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND,
        NtStatus.STATUS_NOT_A_DIRECTORY, NtStatus.STATUS_OBJECT_NAME_INVALID,
    )
}

private class SmbReader(private val client: SMBClient, private val share: DiskShare, private val root: String) : NetworkReader {
    override fun list(onProgress: (Int) -> Unit): NetworkListing {
        val files = ArrayList<NetworkFile>()
        var complete = true
        val queue = ArrayDeque(listOf(root to 0))
        while (queue.isNotEmpty()) {
            val (folder, depth) = queue.removeFirst()
            val entries: List<FileIdBothDirectoryInformation> = try {
                SmbOpener.translated { share.list(folder.replace('/', '\\')) }
            } catch (e: NetworkException) {
                // A folder this user may not see is not part of the album; any other gap means nothing may be removed.
                if (folder == root || e.reason == NetworkException.Reason.UNREACHABLE) throw e
                if (e.reason != NetworkException.Reason.DENIED) complete = false
                continue
            }
            for (e in entries) {
                val name = e.fileName
                if (name.startsWith(".") || name.contains('/') || name.contains('\\') || name.lowercase() in IGNORED) continue
                fun has(a: FileAttributes) = e.fileAttributes and a.value != 0L
                if (has(FileAttributes.FILE_ATTRIBUTE_HIDDEN) || has(FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT)) continue
                val path = if (folder.isEmpty()) name else "$folder/$name"
                if (has(FileAttributes.FILE_ATTRIBUTE_DIRECTORY)) {
                    if (depth < MAX_DEPTH) queue += path to depth + 1
                } else if (name.substringAfterLast('.', "").lowercase() in PHOTOS && e.endOfFile in 1..MAX_BYTES) {
                    files += NetworkFile(path, e.endOfFile, e.lastWriteTime.toEpochMillis())
                }
            }
            if (files.size > MAX_FILES) { complete = false; break }
            onProgress(files.size)
        }
        return NetworkListing(files, complete)
    }

    override fun read(path: String, to: OutputStream) = SmbOpener.translated {
        share.openFile(
            path.replace('/', '\\'), EnumSet.of(AccessMask.GENERIC_READ), null, EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
            SMB2CreateDisposition.FILE_OPEN, null,
        ).use { file ->
            val buffer = ByteArray(256 * 1024)
            var at = 0L
            while (at <= MAX_BYTES) {
                val n = file.read(buffer, at)
                if (n <= 0) break
                to.write(buffer, 0, n)
                at += n
            }
        }
    }

    override fun close() { runCatching { client.close() } }

    private companion object {
        const val MAX_DEPTH = 12
        const val MAX_FILES = 50_000
        const val MAX_BYTES = 150L * 1024 * 1024
        val PHOTOS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp")
        /** Thumbnails and bins that network drives and Windows keep next to the photos. */
        val IGNORED = setOf("@eadir", "#recycle", "@recycle", "@recently-snapshot", "#snapshot", "\$recycle.bin", "system volume information", "lost+found")
    }
}
