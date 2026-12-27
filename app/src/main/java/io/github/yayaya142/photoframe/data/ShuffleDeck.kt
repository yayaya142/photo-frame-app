package io.github.yayaya142.photoframe.data

import kotlin.random.Random

/**
 * Random order without repeats: every photo is shown once before any photo returns.
 *
 * "Shown in this round" is stored with each photo, so closing the app continues the round instead
 * of starting over, and photos added in the middle simply join the ones that are left.
 */
class ShuffleDeck(private val random: Random = Random.Default) {

    sealed interface Pick {
        data class Show(val photo: Photo, val startsNewRound: Boolean) : Pick
        data object Nothing : Pick
    }

    /** @param skip photos that must not come up now, such as the one on the screen. */
    fun next(photos: Collection<Photo>, skip: Set<String> = emptySet()): Pick {
        val ready = photos.filter { it.ready }
        if (ready.isEmpty()) return Pick.Nothing
        val fresh = ready.filter { !it.shown && it.id !in skip }
        if (fresh.isNotEmpty()) {
            // Someone who just added photos to the album is looking for them.
            val added = fresh.filter { it.lastShown == JUST_ADDED }
            val from = if (added.isNotEmpty() && random.nextBoolean()) added else fresh
            return Pick.Show(from.random(random), false)
        }

        // Everything on the device was shown. If more of the album is still waiting to be
        // downloaded the round is not over, so repeat the photos not seen for the longest time.
        val waiting = photos.any { !it.hidden && !it.shown && !it.ready }
        val candidates = ready.filter { it.id !in skip }.ifEmpty { ready }
        return Pick.Show(leastRecent(candidates).random(random), startsNewRound = !waiting)
    }

    /** A companion for [first] that fits next to it, or null. Never forces a repeat. */
    fun partner(first: Photo, photos: Collection<Photo>, skip: Set<String>, matches: (Photo) -> Boolean): Photo? =
        photos.filter { it.ready && !it.shown && it.id != first.id && it.id !in skip && matches(it) }
            .ifEmpty { return null }
            // A photo from the same days makes a nicer pair than a random one.
            .let { all ->
                val near = all.filter { first.takenAt != 0L && kotlin.math.abs(it.takenAt - first.takenAt) < 3 * DAY }
                near.ifEmpty { all }.random(random)
            }

    /** The half that rested longest, so a new round does not open with what just ended the last. */
    private fun leastRecent(photos: List<Photo>): List<Photo> =
        photos.sortedBy { it.lastShown }.take((photos.size + 1) / 2)

    companion object {
        /** Value of [Photo.lastShown] for a photo that joined an album already on display. */
        const val JUST_ADDED = -1L
        private const val DAY = 24 * 60 * 60 * 1000L
    }
}
