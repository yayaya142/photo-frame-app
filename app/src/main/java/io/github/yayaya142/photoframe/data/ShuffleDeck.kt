package io.github.yayaya142.photoframe.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.random.Random

/** In which order photos are shown, and which of them may come up more often than their turn. */
data class Taste(val order: Order = Order.SHUFFLE, val favorites: Boolean = false, val onThisDay: Boolean = false, val slideMs: Long = 15_000) {
    val inOrder get() = order == Order.NEWEST || order == Order.OLDEST || order == Order.NAME

    /** Ends with the id, so that photos of the same moment always keep their order. */
    val compare: Comparator<Photo> get() = when (order) {
        Order.OLDEST -> compareBy<Photo> { it.takenAt }.thenBy { it.id }
        Order.NAME -> Comparator<Photo> { a, b -> natural(a.url, b.url) }.thenBy { it.id }
        else -> compareByDescending<Photo> { it.takenAt }.thenBy { it.id }
    }

    companion object {
        /** "Beach 9" before "Beach 10". */
        fun natural(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                if (a[i].isDigit() && b[j].isDigit()) {
                    val m = a.runFrom(i)
                    val n = b.runFrom(j)
                    val x = m.trimStart('0')
                    val y = n.trimStart('0')
                    if (x.length != y.length) return x.length - y.length
                    x.compareTo(y).let { if (it != 0) return it }
                    i += m.length; j += n.length
                } else {
                    val d = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                    if (d != 0) return d
                    i++; j++
                }
            }
            return (a.length - i) - (b.length - j)
        }

        private fun String.runFrom(at: Int): String {
            var end = at
            while (end < length && this[end].isDigit()) end++
            return substring(at, end)
        }
    }
}

/** The day a photo was taken, where it was taken. Null when nobody knows. */
fun Photo.day(): LocalDate? {
    if (takenAt == 0L) return null
    val zone: ZoneId = tzOffsetMs?.let { ZoneOffset.ofTotalSeconds(it / 1000) } ?: ZoneId.systemDefault()
    return Instant.ofEpochMilli(takenAt).atZone(zone).toLocalDate()
}

/**
 * Picks photos so that every one is shown once before any returns, at random or in a chosen order.
 *
 * Plain chance does not feel random: it shows five photos of one afternoon in a row and brings a
 * photo back minutes after it was seen. So a shuffle here also keeps photos of the same days and
 * folders apart, and lets no photo return before about half of the others were shown.
 *
 * "Shown in this round" is stored with each photo, so closing the app continues the round instead
 * of starting over, and photos added in the middle simply join the ones that are left.
 */
class ShuffleDeck(
    private val random: Random = Random.Default,
    private val now: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
) {
    sealed interface Pick {
        data class Show(val photo: Photo, val startsNewRound: Boolean) : Pick
        data object Nothing : Pick
    }

    /** Slides since one that was only just added to the album, and new photos in a row. */
    private var sinceAdded = 2
    private var newInRow = 0

    /** @param skip photos that must not come up now, such as the one on the screen. */
    fun next(photos: Collection<Photo>, skip: Set<String> = emptySet(), taste: Taste = Taste()): Pick {
        val ready = photos.filter { it.ready }
        if (ready.isEmpty()) return Pick.Nothing
        val candidates = ready.filter { it.id !in skip }.ifEmpty { ready }
        val fresh = ready.filter { !it.shown && it.id !in skip }
        // If more of the album is still waiting to be downloaded the round is not over, and
        // photos that were already shown fill in.
        val waiting = photos.any { !it.hidden && !it.shown && !it.ready }
        if (taste.inOrder) return when {
            fresh.isNotEmpty() -> Pick.Show(fresh.minWith(taste.compare), false)
            waiting -> Pick.Show(candidates.minBy { it.lastShown }, false)
            else -> Pick.Show(candidates.minWith(taste.compare), true)
        }

        val seen = Seen(ready)
        sinceAdded++
        val new = if (taste.order == Order.NEW_OFTEN && ready.size >= 10) newest(ready) else emptySet()
        val photo = extra(candidates, seen, taste) ?: added(fresh, seen) ?: new(candidates, new, seen, taste)
        if (photo != null) return Pick.Show(photo, false).also { count(photo, new) }

        // New photos have their own turns, so that they are not used up at the start of a round.
        val others = fresh.filter { it.id !in new }
        val pick = if (others.isNotEmpty()) Pick.Show(varied(seen.rested(others), seen), false)
        else Pick.Show(varied(leastRecent(candidates.filter { it.id !in new }.ifEmpty { candidates }), seen), startsNewRound = !waiting)
        return pick.also { count(it.photo, new) }
    }

    private fun count(photo: Photo, new: Set<String>) { newInRow = if (photo.id in new) newInRow + 1 else 0 }

    /** What was on the screen lately, the last one first. */
    private inner class Seen(ready: List<Photo>) {
        private val order = ready.filter { it.lastShown > 0 }.sortedByDescending { it.lastShown }
        val last = order.take(12)
        /** The half of the album that was shown last. Without this a new round could soon repeat the end of the one before. */
        private val half = order.take(ready.size / 2).mapTo(HashSet()) { it.id }

        fun rested(photos: List<Photo>) = photos.filter { it.id !in half }.ifEmpty { photos }
        /** For photos that may come back early: not before half of the album was shown, or three hours. */
        fun mayReturn(photos: List<Photo>): List<Photo> { val since = now() - REST_MS; return photos.filter { it.id !in half || it.lastShown in 1 until since } }
    }

    /** The share of slides at which [count] photos last until the first of them may return. */
    private fun share(count: Int, all: Int, taste: Taste) = count / minOf(all / 2f, REST_MS / taste.slideMs.toFloat()).coerceAtLeast(1f)

    /** Now and then a photo that is wanted more often, even if it already had its turn. */
    private fun extra(photos: List<Photo>, seen: Seen, taste: Taste): Photo? {
        if (taste.onThisDay) {
            val day = today()
            fun ofToday(p: Photo) = p.day()?.let { it.month == day.month && it.dayOfMonth == day.dayOfMonth && it.year < day.year } == true
            if (random.nextFloat() < .25f && seen.last.take(3).none(::ofToday)) pick(photos.filter(::ofToday), seen)?.let { return it }
        }
        if (taste.favorites) {
            val loved = photos.filter { it.favorite }
            if (random.nextFloat() < share(loved.size, photos.size, taste).coerceIn(.04f, .25f)) pick(loved, seen)?.let { return it }
        }
        return null
    }

    /** Someone who just added photos to the album is looking for them, but not for fifty in a row. */
    private fun added(fresh: List<Photo>, seen: Seen): Photo? {
        if (sinceAdded < 3 || random.nextInt(4) == 0) return null
        val added = fresh.filter { it.lastShown == JUST_ADDED }.ifEmpty { return null }
        sinceAdded = 0
        return varied(added, seen)
    }

    private fun new(photos: List<Photo>, new: Set<String>, seen: Seen, taste: Taste): Photo? {
        if (new.isEmpty() || newInRow >= 2 || random.nextFloat() >= share(new.size, photos.size, taste).coerceIn(.2f, .5f)) return null
        val all = photos.filter { it.id in new }
        // The last weeks a little more than the rest of the year.
        val latest = if (random.nextInt(5) == 0) all.sortedByDescending { it.takenAt }.take((all.size + 3) / 4) else emptyList()
        // Two new ones may follow each other, but not two of the same days.
        return (pick(latest, seen) ?: pick(all, seen))?.takeIf { photo -> seen.last.take(2).none { alike(photo, it) >= .7f } }
    }

    /** Photos of the last year. Of an album that has few of them, or little else, the newest part. */
    private fun newest(photos: List<Photo>): Set<String> {
        val dated = photos.filter { it.takenAt != 0L }.sortedByDescending { it.takenAt }
        val year = today().minusYears(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return dated.take(dated.count { it.takenAt > year }.coerceIn(photos.size * 15 / 100, photos.size * 2 / 5)).mapTo(HashSet()) { it.id }
    }

    private fun pick(photos: List<Photo>, seen: Seen): Photo? = seen.mayReturn(photos).ifEmpty { null }?.let { varied(it, seen) }

    /**
     * Of a few random photos, the one whose days and folder were on the screen the least, compared
     * to how many of the photos are from there. A big trip still comes up often, but not all at once
     * and not all at the end.
     */
    private fun varied(photos: List<Photo>, seen: Seen): Photo {
        if (photos.size < 2 || seen.last.isEmpty()) return photos.random(random)
        val crowd = if (photos.size > 300) List(300) { photos.random(random) } else photos
        return List(6) { photos.random(random) }.minBy { photo ->
            var weight = 1f
            var total = 0f
            var lately = 0f
            for (other in seen.last) { lately += weight * alike(photo, other); total += weight; weight *= .8f }
            // A little chance, or single photos would always lose against those of a big event.
            lately / total - crowd.sumOf { alike(photo, it).toDouble() }.toFloat() / crowd.size + random.nextFloat() * .05f
        }
    }

    private fun alike(a: Photo, b: Photo): Float {
        val apart = if (a.takenAt == 0L || b.takenAt == 0L) Long.MAX_VALUE else abs(a.takenAt - b.takenAt)
        val time = when { apart < DAY -> 1f; apart < 7 * DAY -> .7f; apart < 45 * DAY -> .3f; else -> 0f }
        return if (time < .4f && a.folder.isNotEmpty() && a.folder == b.folder) .4f else time
    }

    /** A companion for [first] that fits next to it, or null. Never forces a repeat. */
    fun partner(first: Photo, photos: Collection<Photo>, skip: Set<String>, taste: Taste = Taste(), matches: (Photo) -> Boolean): Photo? {
        val ready = photos.filter { it.ready }
        val all = ready.filter { !it.shown && it.id != first.id && it.id !in skip && matches(it) }
        if (all.isEmpty()) return null
        if (taste.inOrder) return all.minWith(taste.compare)
        val rested = Seen(ready).rested(all)
        // A photo from the same days makes a nicer pair than a random one.
        val near = rested.filter { first.takenAt != 0L && abs(it.takenAt - first.takenAt) < 3 * DAY }
        return near.ifEmpty { rested }.random(random)
    }

    /** The half that rested longest, so a new round does not open with what just ended the last. */
    private fun leastRecent(photos: List<Photo>): List<Photo> =
        photos.sortedBy { it.lastShown }.take((photos.size + 1) / 2)

    companion object {
        /** Value of [Photo.lastShown] for a photo that joined an album already on display. */
        const val JUST_ADDED = -1L
        /** After this even a favorite or new photo of a very large album may return. */
        const val REST_MS = 3 * 60 * 60 * 1000L
        private const val DAY = 24 * 60 * 60 * 1000L
    }
}
