package io.github.yayaya142.photoframe.sync

import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.ShuffleDeck
import io.github.yayaya142.photoframe.google.AlbumParser
import io.github.yayaya142.photoframe.google.AlbumSnapshot
import io.github.yayaya142.photoframe.google.RemotePhoto

/** What the last sync ran into. The slideshow never shows these; the settings do. */
enum class SyncError { OFFLINE, UNAVAILABLE, FORMAT, PARTIAL, EMPTY, BIG_REMOVAL, PERMISSION, STORAGE, SIGN_IN, NOT_APPROVED, NO_ALBUMS, NET_UNREACHABLE, NET_DENIED, NET_MISSING, UNKNOWN }

data class SyncPlan(
    val upserts: List<Photo>,
    val removals: List<String>,
    val error: SyncError?,
    /** A large removal was held back and has to be seen again before it is believed. */
    val heldRemoval: Boolean = false,
)

/** Decides what a listing changes. Pure, because this is what protects the photos from Google. */
object SyncPlanner {
    private const val BIG_REMOVAL_MIN = 10

    fun plan(existing: List<Photo>, album: AlbumSnapshot, removalConfirmed: Boolean): SyncPlan {
        if (album.photos.isEmpty()) return SyncPlan(emptyList(), emptyList(), SyncError.EMPTY)
        val real = existing.filterNot { it.id.startsWith(AlbumParser.SCRAPED_ID) }
        // Scraped addresses carry no ids, so merging them would duplicate every photo.
        if (album.scraped && real.isNotEmpty()) return SyncPlan(emptyList(), emptyList(), SyncError.FORMAT)

        val byId = existing.associateBy { it.id }
        val upserts = album.photos.mapNotNull { merge(byId[it.id], it) }
            .map { if (existing.isNotEmpty() && it.id !in byId) it.copy(lastShown = ShuffleDeck.JUST_ADDED) else it }
        if (!album.complete) {
            return SyncPlan(upserts, emptyList(), if (album.scraped) SyncError.FORMAT else SyncError.PARTIAL)
        }
        val listed = album.photos.mapTo(HashSet()) { it.id }
        val gone = existing.filter { it.id !in listed }.map { it.id }
        val goneReal = real.count { it.id !in listed }
        val big = goneReal >= BIG_REMOVAL_MIN && goneReal * 2 > real.size
        return if (big && !removalConfirmed) SyncPlan(upserts, emptyList(), SyncError.BIG_REMOVAL, heldRemoval = true)
        else SyncPlan(upserts, gone, null)
    }

    /** Null when nothing changed, so an ordinary sync writes nothing. */
    private fun merge(old: Photo?, new: RemotePhoto): Photo? {
        if (old == null) return new.toPhoto()
        val updated = old.copy(
            url = new.url, width = new.width, height = new.height, takenAt = new.takenAt, tzOffsetMs = new.tzOffsetMs,
        )
        return updated.takeIf { it != old }
    }

    fun RemotePhoto.toPhoto() = Photo(id, url, width, height, takenAt, tzOffsetMs)

    /** Files to give up so that [incoming] more bytes fit in [limit]. Null when it cannot be done. */
    fun victims(photos: List<Photo>, limit: Long, incoming: Long): List<Photo>? {
        var over = photos.sumOf { it.bytes } + incoming - limit
        if (over <= 0) return emptyList()
        val result = ArrayList<Photo>()
        // Only photos that had their turn; one that was not shown yet is never traded for another.
        for (p in photos.filter { it.file != null && (it.shown || it.hidden) }.sortedBy { if (it.hidden) 0 else it.lastShown }) {
            result += p
            over -= p.bytes
            if (over <= 0) return result
        }
        return null
    }

    /** After the limit was lowered: what has to go, photos already shown first. */
    fun trim(photos: List<Photo>, limit: Long): List<Photo> {
        var over = photos.sumOf { it.bytes } - limit
        val order = photos.filter { it.file != null }
            .sortedWith(compareBy({ !it.hidden }, { !it.shown }, { it.lastShown }))
        return order.takeWhile { p -> (over > 0).also { over -= p.bytes } }
    }
}
