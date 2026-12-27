package io.github.yayaya142.photoframe.local

import android.Manifest.permission.ACCESS_MEDIA_LOCATION
import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import androidx.exifinterface.media.ExifInterface
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class DeviceAlbum(val id: String, val name: String, val count: Int, val cover: Uri)

enum class PhotoAccess { NONE, PARTIAL, FULL }

/** Albums and folders on the device itself. Photos are read in place and never copied. */
object LocalAlbums {
    const val ALL = "*"
    private val collection: Uri = Media.EXTERNAL_CONTENT_URI
    private const val MAX_FOLDER_DEPTH = 6

    /** What to ask for on this Android version. */
    val permissions: Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED, ACCESS_MEDIA_LOCATION)
        Build.VERSION.SDK_INT == 33 -> arrayOf(READ_MEDIA_IMAGES, ACCESS_MEDIA_LOCATION)
        else -> arrayOf(READ_EXTERNAL_STORAGE, ACCESS_MEDIA_LOCATION)
    }

    fun access(context: Context): PhotoAccess {
        fun granted(p: String) = context.checkSelfPermission(p) == PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT < 33 -> if (granted(READ_EXTERNAL_STORAGE)) PhotoAccess.FULL else PhotoAccess.NONE
            granted(READ_MEDIA_IMAGES) -> PhotoAccess.FULL
            Build.VERSION.SDK_INT >= 34 && granted(READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.PARTIAL
            else -> PhotoAccess.NONE
        }
    }

    fun hasAccess(context: Context, source: Source): Boolean = when (source.type) {
        SourceType.FOLDER -> context.contentResolver.persistedUriPermissions.any { it.uri.toString() == source.value && it.isReadPermission }
        else -> access(context) != PhotoAccess.NONE
    }

    fun albums(context: Context): List<DeviceAlbum> {
        val found = LinkedHashMap<String, DeviceAlbum>()
        var total = 0
        var newest: Uri? = null
        context.contentResolver.query(
            collection, arrayOf(Media._ID, Media.BUCKET_ID, Media.BUCKET_DISPLAY_NAME), null, null,
            "${Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                if (newest == null) newest = uri
                total++
                val id = c.getString(1) ?: continue
                val old = found[id]
                found[id] = old?.copy(count = old.count + 1) ?: DeviceAlbum(id, c.getString(2) ?: "/", 1, uri)
            }
        }
        val all = newest?.let { listOf(DeviceAlbum(ALL, "", total, it)) }.orEmpty()
        return all + found.values.sortedByDescending { it.count }
    }

    /** @param known photos already in the index: their state is kept and files are not re-read. */
    fun list(context: Context, source: Source, known: Map<String, Photo>): List<Photo> =
        if (source.type == SourceType.FOLDER) listFolder(context, Uri.parse(source.value), known)
        else listAlbum(context, source.value, known)

    private fun listAlbum(context: Context, bucket: String, known: Map<String, Photo>): List<Photo> {
        val out = ArrayList<Photo>()
        context.contentResolver.query(
            collection,
            arrayOf(Media._ID, Media.WIDTH, Media.HEIGHT, Media.ORIENTATION, Media.DATE_TAKEN, Media.DATE_MODIFIED),
            if (bucket == ALL) null else "${Media.BUCKET_ID}=?",
            if (bucket == ALL) null else arrayOf(bucket),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, c.getLong(0)).toString()
                val turned = c.getInt(3) % 180 != 0
                val w = c.getInt(if (turned) 2 else 1)
                val h = c.getInt(if (turned) 1 else 2)
                val fresh = Photo(uri, uri, w, h, c.getLong(4), null)
                out += known[uri]?.let { old ->
                    // Sizes learned by decoding win over a media store that does not know them.
                    if (w == 0 || h == 0) old.copy(takenAt = fresh.takenAt)
                    else old.copy(width = w, height = h, takenAt = fresh.takenAt)
                } ?: fresh
            }
        }
        return out
    }

    private fun listFolder(context: Context, tree: Uri, known: Map<String, Photo>): List<Photo> {
        val out = ArrayList<Photo>()
        val root = DocumentsContract.getTreeDocumentId(tree)
        val queue = ArrayDeque(listOf(root to 0))
        while (queue.isNotEmpty()) {
            val (folder, depth) = queue.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
            val cursor = context.contentResolver.query(
                children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE), null, null, null,
            ) ?: throw IOException("Folder is not available") // Never mistake half a folder for all of it.
            cursor.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val mime = c.getString(1).orEmpty()
                    if (mime == Document.MIME_TYPE_DIR) {
                        if (depth < MAX_FOLDER_DEPTH) queue += id to depth + 1
                    } else if (mime.startsWith("image/") && "svg" !in mime) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        out += known[uri.toString()] ?: readDetails(context, uri)
                    }
                }
            }
        }
        return out
    }

    private fun readDetails(context: Context, uri: Uri): Photo {
        val id = uri.toString()
        return try {
            context.contentResolver.openInputStream(uri)!!.use { stream ->
                val exif = ExifInterface(stream)
                val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                val turned = exif.rotationDegrees % 180 != 0
                Photo(id, id, if (turned) h else w, if (turned) w else h, takenAt(exif), null)
            }
        } catch (_: Exception) {
            Photo(id, id, 0, 0, 0, null)
        }
    }

    /** Cameras write local time without a zone; the tablet's own zone is the best guess. */
    internal fun takenAt(exif: ExifInterface): Long = try {
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
        LocalDateTime.parse(text, exifDate).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    } catch (_: Exception) {
        0
    }
    private val exifDate = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)

    /** Coordinates stored in the photo itself, or null. */
    fun coordinates(context: Context, photo: Photo): DoubleArray? = try {
        var uri = Uri.parse(photo.url)
        if (uri.authority == MediaStore.AUTHORITY && context.checkSelfPermission(ACCESS_MEDIA_LOCATION) == PERMISSION_GRANTED) {
            uri = MediaStore.setRequireOriginal(uri)
        }
        context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).latLong }
            ?.takeIf { it[0] != 0.0 || it[1] != 0.0 }
    } catch (_: Exception) {
        null
    }
}
