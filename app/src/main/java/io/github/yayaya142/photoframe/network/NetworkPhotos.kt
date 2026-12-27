package io.github.yayaya142.photoframe.network

import android.content.Context
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.google.AlbumSnapshot
import io.github.yayaya142.photoframe.google.RemotePhoto
import io.github.yayaya142.photoframe.local.PickedPhotos
import io.github.yayaya142.photoframe.show.Images
import java.io.File
import java.security.MessageDigest

/** Photos in a folder of a computer or network drive at home. They are kept in the size of the screen. */
class NetworkPhotos(private val context: Context, private val store: NetworkStore, private val opener: NetworkOpener) {
    private var reader: NetworkReader? = null

    private fun open(login: NetworkLogin?) = opener.open(login ?: throw NetworkException(NetworkException.Reason.DENIED))

    /** @param login one that is being tried, or null for the saved one */
    fun list(login: NetworkLogin?, repo: PhotoRepository, onProgress: (Int) -> Unit): AlbumSnapshot {
        val listing = open(login ?: store.login).use { it.list(onProgress) }
        val known = repo.all().associateBy { it.id }
        return AlbumSnapshot(null, listing.files.map { file ->
            // A photo that was edited is a new photo, so its new version is fetched.
            val id = "net:" + sha("${file.path}\n${file.size}\n${file.changedAt}")
            val old = known[id]?.takeIf { it.file != null }
            RemotePhoto(id, "net:${file.path}", old?.width ?: 0, old?.height ?: 0, old?.takenAt ?: file.changedAt, null)
        }, listing.files.size, 0, null, listing.complete, false)
    }

    /** One connection serves a whole round of downloads. */
    @Synchronized private fun shared(): NetworkReader = reader ?: open(store.login).also { reader = it }

    fun download(photo: Photo, edge: Int, repo: PhotoRepository) {
        val original = File.createTempFile("net", null, context.cacheDir)
        val small = File.createTempFile("net", ".jpg", context.cacheDir)
        try {
            val connection = shared()
            try {
                original.outputStream().use { connection.read(photo.url.removePrefix("net:"), it) }
            } catch (e: NetworkException) {
                if (e.reason == NetworkException.Reason.UNREACHABLE) drop(connection)
                throw e
            }
            // Photos arrive in camera size; one at a time is what a small tablet can hold in memory.
            val size = synchronized(this) { PickedPhotos.shrink(original, small, edge) }
            val taken = PickedPhotos.takenAt(original)
            small.inputStream().use { repo.store(photo, it, small.length(), Images::isImage) }
            repo.setTaken(photo.id, size.width, size.height, if (taken > 0) taken else photo.takenAt)
        } finally {
            original.delete()
            small.delete()
        }
    }

    @Synchronized private fun drop(broken: NetworkReader) { if (reader === broken) reader = null; broken.close() }
    @Synchronized fun close() { reader?.close(); reader = null }

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
}
