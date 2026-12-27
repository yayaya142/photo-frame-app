package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Order
import io.github.yayaya142.photoframe.data.ShuffleDeck
import io.github.yayaya142.photoframe.data.Taste
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuffleDeckTest {
    private val photos = LinkedHashMap<String, Photo>()
    private var time = 1L

    private fun add(id: String, w: Int = 4, h: Int = 3, file: String? = id, taken: Long = 0) {
        photos[id] = Photo(id, "https://x/$id", w, h, taken, null, file)
    }

    private fun draw(deck: ShuffleDeck): String {
        val pick = deck.next(photos.values) as ShuffleDeck.Pick.Show
        if (pick.startsNewRound) photos.replaceAll { _, p -> p.copy(shown = false) }
        photos[pick.photo.id] = photos.getValue(pick.photo.id).copy(shown = true, lastShown = time++)
        return pick.photo.id
    }

    @Test fun `every photo once before any repeats, across restarts`() {
        repeat(500) { add("$it") }
        // A new deck object every few photos is what reopening the app looks like.
        val round = List(500) { i -> draw(ShuffleDeck(Random(i / 7))) }
        assertEquals(500, round.toSet().size)
        val second = List(500) { draw(ShuffleDeck()) }
        assertEquals(500, second.toSet().size)
        assertNotEquals(round, second)
    }

    @Test fun `a new round does not start with what was just shown`() {
        repeat(40) { add("$it") }
        val deck = ShuffleDeck()
        val order = List(40) { draw(deck) }
        assertFalse(draw(deck) in order.takeLast(20))
    }

    @Test fun `photos added later join the same round`() {
        repeat(10) { add("$it") }
        val deck = ShuffleDeck()
        repeat(6) { draw(deck) }
        add("new")
        assertTrue("new" in List(5) { draw(deck) })
    }

    @Test fun `photos that were just added come up early`() {
        repeat(400) { add("$it") }
        add("new")
        photos["new"] = photos.getValue("new").copy(lastShown = ShuffleDeck.JUST_ADDED)
        val deck = ShuffleDeck(Random(3))
        assertTrue("new" in List(12) { draw(deck) })
    }

    @Test fun `waiting downloads do not end the round`() {
        repeat(4) { add("$it") }
        add("waiting", file = null)
        val deck = ShuffleDeck()
        repeat(4) { draw(deck) }
        assertFalse((deck.next(photos.values) as ShuffleDeck.Pick.Show).startsNewRound)
        photos["waiting"] = photos.getValue("waiting").copy(file = "f")
        assertEquals("waiting", draw(deck))
    }

    @Test fun `small and empty albums`() {
        val deck = ShuffleDeck()
        assertEquals(ShuffleDeck.Pick.Nothing, deck.next(emptyList()))
        add("a")
        assertEquals(listOf("a", "a", "a"), List(3) { draw(deck) })
        val only = deck.next(photos.values, skip = setOf("a")) as ShuffleDeck.Pick.Show
        assertEquals("a", only.photo.id)
    }

    @Test fun `hidden photos stay away`() {
        add("a"); add("b")
        photos["b"] = photos.getValue("b").copy(hidden = true)
        assertEquals(setOf("a"), List(6) { draw(ShuffleDeck()) }.toSet())
    }

    @Test fun `partners match and prefer the same days`() {
        val day = 86_400_000L
        add("first", 3, 4, taken = 100 * day)
        add("wide", 4, 3, taken = 100 * day)
        add("far", 3, 4, taken = 900 * day)
        add("near", 3, 4, taken = 101 * day)
        val deck = ShuffleDeck()
        val tall: (Photo) -> Boolean = { it.height > it.width }
        assertEquals("near", deck.partner(photos.getValue("first"), photos.values, emptySet(), matches = tall)?.id)
        assertEquals("far", deck.partner(photos.getValue("first"), photos.values, setOf("near"), matches = tall)?.id)
        assertNull(deck.partner(photos.getValue("first"), photos.values, setOf("near", "far"), matches = tall))
    }

    private fun draw(deck: ShuffleDeck, taste: Taste): String {
        val pick = deck.next(photos.values, taste = taste) as ShuffleDeck.Pick.Show
        if (pick.startsNewRound) photos.replaceAll { _, p -> p.copy(shown = false) }
        photos[pick.photo.id] = photos.getValue(pick.photo.id).copy(shown = true, lastShown = time++)
        return pick.photo.id
    }

    @Test fun `in order, around and around, also when one is added`() {
        add("b", taken = 20); add("c", taken = 30); add("a", taken = 10)
        val deck = ShuffleDeck()
        assertEquals("c b a c b".split(" "), List(5) { draw(deck, Taste(Order.NEWEST)) })
        photos.replaceAll { _, p -> p.copy(shown = false) }
        assertEquals("a b c a".split(" "), List(4) { draw(deck, Taste(Order.OLDEST)) })
        add("d", taken = 40)
        assertEquals("b c d a".split(" "), List(4) { draw(deck, Taste(Order.OLDEST)) })
    }

    @Test fun `names are sorted as a person would`() {
        val names = listOf("Trip/IMG 2.jpg", "trip/img 10.jpg", "Trip/IMG 010b.jpg", "Beach/9.jpg", "Beach/10.jpg", "Beach/100000000000000000000.jpg")
        assertEquals(
            listOf("Beach/9.jpg", "Beach/10.jpg", "Beach/100000000000000000000.jpg", "Trip/IMG 2.jpg", "trip/img 10.jpg", "Trip/IMG 010b.jpg"),
            names.shuffled(Random(2)).sortedWith(Taste::natural),
        )
    }

    /** How often each photo came up in [n] draws, ten seconds of clock between them. */
    private fun counts(n: Int, taste: Taste, today: LocalDate = LocalDate.of(2026, 7, 1)): Map<String, Int> {
        var clock = 10 * ShuffleDeck.REST_MS
        val deck = ShuffleDeck(Random(7), { clock }, { today })
        return List(n) {
            clock += 60_000
            time = clock
            draw(deck, taste)
        }.groupingBy { it }.eachCount()
    }

    @Test fun `new photos, favorites and memories come up more often, and all others still come`() {
        val day = 86_400_000L
        repeat(600) { add("$it", taken = (1 + it) * day) }
        val fresh = counts(3000, Taste(Order.NEW_OFTEN))
        assertEquals(600, fresh.size)
        val newest = (500 until 600).sumOf { fresh["$it"] ?: 0 }
        assertTrue("$newest of 3000", newest in 1300..2100)

        photos.replaceAll { _, p -> p.copy(shown = false, lastShown = 0, favorite = p.id.toInt() in 40 until 60) }
        val loved = counts(3000, Taste(favorites = true))
        assertEquals(600, loved.size)
        assertTrue("${loved["45"]} and ${loved["200"]}", loved.getValue("45") > 3 * loved.getValue("200"))

        photos.replaceAll { _, p -> p.copy(shown = false, lastShown = 0, favorite = false) }
        add("memory", taken = LocalDate.of(2019, 7, 1).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli())
        val that = counts(1200, Taste(onThisDay = true))
        // Once an hour or so, not again and again.
        assertTrue("${that["memory"]} times in 20 hours", that.getValue("memory") in 10..22)
        assertTrue(counts(1200, Taste(onThisDay = true), LocalDate.of(2026, 7, 2)).getValue("memory") < 5)
    }
}
