package io.github.yayaya142.photoframe.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.random.Random

/** In which order photos are shown, and which of them may come up more often than their turn. */
data class Taste(val order: Order = Order.SHUFFLE, val favorites: Boolean = false, val onThisDay: Boolean = false) {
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

    /** @param skip photos that must not come up now, such as the one on the screen. */
    fun next(photos: Collection<Photo>, skip: Set<String> = emptySet(), taste: Taste = Taste()): Pick {
        val ready = photos.filter { it.ready }
        if (ready.isEmpty()) return Pick.Nothing
        val candidates = ready.filter { it.id !in skip }.ifEmpty { ready }
        if (!taste.inOrder) extra(candidates, taste)?.let { return Pick.Show(it, false) }

        val fresh = ready.filter { !it.shown && it.id !in skip }
        if (fresh.isNotEmpty()) {
            if (taste.inOrder) return Pick.Show(fresh.minWith(taste.compare), false)
            // Someone who just added photos to the album is looking for them.
            val added = fresh.filter { it.lastShown == JUST_ADDED }
            val from = if (added.isNotEmpty() && random.nextBoolean()) added else fresh
            return Pick.Show(from.random(random), false)
        }

        // Everything on the device was shown. If more of the album is still waiting to be
        // downloaded the round is not over, so repeat the photos not seen for the longest time.
        val waiting = photos.any { !it.hidden && !it.shown && !it.ready }
        val photo = when {
            !taste.inOrder -> leastRecent(candidates).random(random)
            waiting -> candidates.minBy { it.lastShown }
            else -> candidates.minWith(taste.compare)
        }
        return Pick.Show(photo, startsNewRound = !waiting)
    }

    /** Now and then a photo that is wanted more often, even if it already had its turn. */
    private fun extra(photos: List<Photo>, taste: Taste): Photo? {
        val rested = now() - REST_MS
        fun some(chance: Float, pool: () -> List<Photo>): Photo? {
            if (random.nextFloat() >= chance) return null
            val found = pool().filter { it.lastShown < rested }.ifEmpty { return null }
            return leastRecent(found).random(random)
        }
        if (taste.onThisDay) {
            val day = today()
            some(.25f) { photos.filter { p -> p.day()?.let { it.month == day.month && it.dayOfMonth == day.dayOfMonth && it.year < day.year } == true } }?.let { return it }
        }
        if (taste.favorites) some(.25f) { photos.filter { it.favorite } }?.let { return it }
        if (taste.order == Order.NEW_OFTEN && photos.size >= 10) {
            some(.5f) { photos.sortedByDescending { it.takenAt }.take((photos.size / 6).coerceIn(5, 150)) }?.let { return it }
        }
        return null
    }

    /** A companion for [first] that fits next to it, or null. Never forces a repeat. */
    fun partner(first: Photo, photos: Collection<Photo>, skip: Set<String>, taste: Taste = Taste(), matches: (Photo) -> Boolean): Photo? =
        photos.filter { it.ready && !it.shown && it.id != first.id && it.id !in skip && matches(it) }
            .ifEmpty { return null }
            .let { all ->
                if (taste.inOrder) return@let all.minWith(taste.compare)
                // A photo from the same days makes a nicer pair than a random one.
                val near = all.filter { first.takenAt != 0L && abs(it.takenAt - first.takenAt) < 3 * DAY }
                near.ifEmpty { all }.random(random)
            }

    /** The half that rested longest, so a new round does not open with what just ended the last. */
    private fun leastRecent(photos: List<Photo>): List<Photo> =
        photos.sortedBy { it.lastShown }.take((photos.size + 1) / 2)

    companion object {
        /** Value of [Photo.lastShown] for a photo that joined an album already on display. */
        const val JUST_ADDED = -1L
        /** How long even a favorite stays away after it was shown. */
        const val REST_MS = 60 * 60 * 1000L
        private const val DAY = 24 * 60 * 60 * 1000L
    }
}
