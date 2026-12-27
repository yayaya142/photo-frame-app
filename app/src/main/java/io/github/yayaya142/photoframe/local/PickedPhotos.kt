package io.github.yayaya142.photoframe.local

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Photos the user picked by hand, for example from the albums of the Google account on the tablet.
 * No link and no public album: the app keeps its own copy, in the size of the screen.
 */
object PickedPhotos {
    val source = Source(SourceType.PICKED, "picked", "")

    class Copy(val photo: Photo, val file: File)

    /** Fetches one photo, which for a photo in the cloud means downloading it. */
    fun copy(context: Context, uri: Uri, edge: Int): Copy {
        val original = File.createTempFile("pick", null, context.cacheDir)
        val small = File.createTempFile("pick", ".jpg", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-1")
            (context.contentResolver.openInputStream(uri) ?: throw IOException("Photo cannot be opened")).use { input ->
                DigestInputStream(input, digest).let { from -> original.outputStream().use { from.copyTo(it, 64 * 1024) } }
            }
            // The same photo picked twice has the same content, although its address is different.
            val id = "picked:" + digest.digest().joinToString("") { "%02x".format(it) }
            val size = shrink(original, small, edge)
            return Copy(Photo(id, id, size.width, size.height, takenAt(context, uri, original), null), small)
        } catch (e: Exception) {
            small.delete()
            throw e
        } finally {
            original.delete()
        }
    }

    /** Writes [original], turned upright, in the size of the screen. */
    fun shrink(original: File, small: File, edge: Int): Size {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(original)) { decoder, info, _ ->
            val scale = edge.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            small.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException("Photo cannot be saved") }
            return Size(bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    /** From the photo's own data, 0 when it says nothing. */
    fun takenAt(file: File): Long = runCatching { LocalAlbums.takenAt(ExifInterface(file)) }.getOrDefault(0)

    private fun takenAt(context: Context, uri: Uri, file: File): Long {
        val written = takenAt(file)
        if (written > 0) return written
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0 }
        }.getOrNull() ?: 0
    }

    /** Keeps access until everything was copied, even when the screen is closed meanwhile. */
    fun hold(context: Context, uris: List<Uri>) = uris.forEach {
        runCatching { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Whether access outlives the screen that got it. Android's picker allows that, sharing does not. */
    fun held(context: Context, uris: List<Uri>): Boolean = context.contentResolver.persistedUriPermissions.mapTo(HashSet()) { it.uri }.containsAll(uris)

    /** Photos whose copying was cut off, for example because the tablet was switched off. */
    fun waiting(context: Context): List<Uri> = context.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission && !DocumentsContract.isTreeUri(it.uri) }.map { it.uri }

    fun letGo(context: Context, uri: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}
