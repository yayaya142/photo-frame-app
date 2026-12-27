package io.github.yayaya142.photoframe.data

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class LibraryStats(val total: Int, val ready: Int, val hidden: Int, val bytes: Long)

/**
 * The photos of the current source: an in-memory index backed by [PhotoDb], and the downloaded
 * files. All methods are thread-safe and may touch the disk.
 */
class PhotoRepository(context: Context, private val prefs: Prefs, private val deck: ShuffleDeck = ShuffleDeck()) {
    private val db = PhotoDb(context)
    // Not the system cache folder: Android empties that one, and offline playback depends on this.
    val dir = File(context.filesDir, "photos").apply { mkdirs() }
    private val photos = LinkedHashMap<String, Photo>()
    private var loadedKey: String? = null

    private val _changes = MutableStateFlow(0)
    /** Changes whenever photos are added, removed or become available. */
    val changes: StateFlow<Int> = _changes

    @Synchronized
    private fun ensureLoaded(): String? {
        val key = prefs.source?.key
        if (key != loadedKey) {
            photos.clear()
            if (key != null) db.load(key).forEach { photos[it.id] = it }
            loadedKey = key
        }
        return key
    }

    @Synchronized fun all(): List<Photo> { ensureLoaded(); return photos.values.toList() }
    @Synchronized fun get(id: String): Photo? { ensureLoaded(); return photos[id] }

    fun stats(): LibraryStats = all().let { list ->
        LibraryStats(list.count { !it.hidden }, list.count { it.ready }, list.count { it.hidden }, list.sumOf { it.bytes })
    }

    private fun taste() = Taste(prefs.order, prefs.favoritesOften, prefs.onThisDay, prefs.intervalSec * 1000L)

    /** Begins at the start, as one expects after choosing another order. */
    @Synchronized
    fun restartRound() {
        val key = ensureLoaded() ?: return
        db.newRound(key)
        photos.replaceAll { _, p -> if (p.shown) p.copy(shown = false) else p }
    }

    /** Next photo of the slideshow, marked as shown. */
    @Synchronized
    fun next(skip: Set<String>): Photo? {
        val key = ensureLoaded() ?: return null
        return when (val pick = deck.next(photos.values, skip, taste())) {
            ShuffleDeck.Pick.Nothing -> null
            is ShuffleDeck.Pick.Show -> {
                if (pick.startsNewRound) {
                    db.newRound(key)
                    photos.replaceAll { _, p -> if (p.shown) p.copy(shown = false) else p }
                }
                markShown(pick.photo.id)
            }
        }
    }

    @Synchronized
    fun partner(first: Photo, skip: Set<String>, matches: (Photo) -> Boolean): Photo? {
        ensureLoaded() ?: return null
        return deck.partner(first, photos.values, skip, taste(), matches)?.let { markShown(it.id) }
    }

    private fun markShown(id: String): Photo? = change(id) { it.copy(shown = true, lastShown = System.currentTimeMillis()) }

    /** Puts photos that were prepared but never reached the screen back into the round. */
    @Synchronized
    fun unshow(ids: Collection<String>) = ids.forEach { id -> change(id) { it.copy(shown = false) } }

    @Synchronized
    fun setHidden(ids: Collection<String>, hidden: Boolean) {
        ids.forEach { id -> change(id) { it.copy(hidden = hidden) } }
        notifyChanged()
    }

    @Synchronized
    fun setFavorite(ids: Collection<String>, favorite: Boolean) = ids.forEach { id -> change(id) { it.copy(favorite = favorite) } }

    @Synchronized
    fun unhideAll() = setHidden(all().filter { it.hidden }.map { it.id }, false)

    /** Learned while decoding: device folders do not always say how large a photo is. */
    @Synchronized
    fun setDetails(id: String, width: Int, height: Int, place: String?) {
        val p = get(id) ?: return
        if (p.width != width || p.height != height || p.place != place) {
            change(id) { it.copy(width = width, height = height, place = place) }
        }
    }

    /** Learned from the photo itself once it was fetched. */
    @Synchronized
    fun setTaken(id: String, width: Int, height: Int, takenAt: Long) { change(id) { it.copy(width = width, height = height, takenAt = takenAt) } }

    @Synchronized
    private fun change(id: String, edit: (Photo) -> Photo): Photo? {
        val key = ensureLoaded() ?: return null
        val updated = edit(photos[id] ?: return null)
        photos[id] = updated
        db.save(key, listOf(updated))
        return updated
    }

    /** Applies a sync. [source] must still be the current source, otherwise nothing happens. */
    @Synchronized
    fun apply(source: Source, upserts: List<Photo>, removals: Collection<String>): Boolean {
        if (ensureLoaded() != source.key) return false
        if (upserts.isEmpty() && removals.isEmpty()) return true
        db.save(source.key, upserts)
        db.delete(source.key, removals)
        upserts.forEach { photos[it.id] = it }
        removals.forEach { id -> photos.remove(id)?.file?.let { File(dir, it).delete() } }
        notifyChanged()
        return true
    }

    @Synchronized
    fun remove(ids: Collection<String>) { apply(prefs.source ?: return, emptyList(), ids) }

    /** Makes [source] the current one and stores its first photos in a single step. */
    @Synchronized
    fun switchTo(source: Source, initial: List<Photo>) {
        val same = prefs.source?.key == source.key
        if (!same) {
            db.save(source.key, initial)
            prefs.source = source
            prefs.pendingRemoval = ""
            db.deleteOtherSources(source.key)
        }
        prefs.source = source
        ensureLoaded()
        if (same) apply(source, initial.filter { it.id !in photos }, emptyList())
        cleanFiles()
        notifyChanged()
    }

    fun fileOf(photo: Photo): File? = photo.file?.let { File(dir, it) }

    /**
     * Stores a downloaded photo. It is written aside and renamed, so an interrupted download can
     * never leave half a photo behind.
     */
    fun store(photo: Photo, input: InputStream, expected: Long, validate: (File) -> Boolean): Boolean {
        val name = sha1(photo.id)
        val temp = File(dir, "$name.tmp")
        try {
            temp.outputStream().use { input.copyTo(it, 64 * 1024) }
            if (temp.length() == 0L || (expected >= 0 && temp.length() != expected)) throw IOException("Download was cut off")
            if (!validate(temp)) throw IOException("Not an image")
            synchronized(this) {
                if (photos[photo.id] == null) return false // removed or switched meanwhile
                if (!temp.renameTo(File(dir, name))) throw IOException("Cannot save photo")
                change(photo.id) { it.copy(file = name, bytes = File(dir, name).length()) }
            }
            notifyChanged()
            return true
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun dropFile(id: String) {
        fileOf(photos[id] ?: return)?.delete()
        change(id) { it.copy(file = null, bytes = 0) }
        notifyChanged()
    }

    /** Removes files nothing points at, and forgets files that disappeared. */
    @Synchronized
    fun cleanFiles() {
        ensureLoaded()
        val used = photos.values.mapNotNullTo(HashSet()) { it.file }
        val present = dir.list().orEmpty().toHashSet()
        present.filter { it !in used }.forEach { File(dir, it).delete() }
        photos.values.filter { it.file != null && it.file !in present }
            .forEach { p -> change(p.id) { it.copy(file = null, bytes = 0) } }
    }

    private fun notifyChanged() = _changes.update { it + 1 }
}
