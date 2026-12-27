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

    /** [n] draws at the pace of a slideshow. */
    private fun play(n: Int, taste: Taste, today: LocalDate = LocalDate.of(2026, 7, 1), seed: Int = 7): List<String> {
        var clock = 1_800_000_000_000
        val deck = ShuffleDeck(Random(seed), { clock }, { today })
        return List(n) { clock += taste.slideMs; time = clock; draw(deck, taste) }
    }

    private fun forget() = photos.replaceAll { _, p -> p.copy(shown = false, lastShown = 0) }

    /** The fewest slides between two showings of the same photo. */
    private fun shortestGap(list: List<String>): Int {
        val last = HashMap<String, Int>()
        return list.withIndex().minOf { (i, id) -> last.put(id, i)?.let { i - it } ?: Int.MAX_VALUE }
    }

    private val day = 86_400_000L
    private fun at(date: LocalDate) = date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** Six years of family photos in bunches, and a holiday last week that has 80 of the 200 of this year. */
    private fun family() {
        val now = at(LocalDate.of(2026, 6, 28))
        val events = Random(1)
        repeat(52) { e -> val start = now - (400 + events.nextInt(1800)) * day; repeat(25) { add("old$e-$it", taken = start + it * 60_000) } }
        repeat(120) { add("year$it", taken = now - (10 + events.nextInt(340)) * day) }
        repeat(80) { add("week$it", taken = now - it * day / 16) }
    }

    @Test fun `nothing returns before half of the album was shown, also between rounds`() {
        repeat(200) { add("$it", taken = (1 + it) * 3 * day) }
        for (seed in 1..5) {
            forget()
            assertTrue(shortestGap(play(1000, Taste(), seed = seed)) >= 95)
        }
    }

    @Test fun `photos of one event do not come one after the other`() {
        family()
        val round = play(1500, Taste())
        assertEquals("every photo once", 1500, round.toSet().size)
        val event = { id: String -> id.substringBefore('-').trimEnd { it.isDigit() && id.startsWith("week") } }
        // By chance alone there would be about 28.
        val close = round.withIndex().count { (i, id) -> i > 0 && event(id) == event(round[i - 1]) }
        assertTrue("$close neighbours of 1500", close <= 12)
        // The big holiday is spread over the whole round, not left for its end.
        for (part in round.chunked(500)) assertTrue(part.count { it.startsWith("week") } in 12..45)
    }

    @Test fun `new photos often, but never a long row of them`() {
        family()
        val taste = Taste(Order.NEW_OFTEN)
        for (seed in 1..4) {
            forget()
            val list = play(4000, taste, seed = seed)
            val new = list.map { !it.startsWith("old") }
            for (part in new.chunked(500)) assertTrue("${part.count { it }} of 500 are new", part.count { it } in 100..240)
            var row = 0
            assertTrue("never more than two in a row", new.maxOf { row = if (it) row + 1 else 0; row } <= 2)
            assertTrue("${shortestGap(list)} slides until one returns", shortestGap(list) >= 500)
            assertTrue("no two of the holiday in a row", list.zipWithNext().count { (a, b) -> a.startsWith("week") && b.startsWith("week") } <= 5)
            assertTrue("the holiday is not everything", list.count { it.startsWith("week") } < list.count { it.startsWith("year") } * 5 / 4)
            assertEquals("all old photos still come", 1300, list.filter { it.startsWith("old") }.toSet().size)
        }
    }

    @Test fun `many photos added at once are mixed in`() {
        family()
        repeat(60) { add("added$it", taken = at(LocalDate.of(2026, 6, 30)) + it * 60_000); photos["added$it"] = photos.getValue("added$it").copy(lastShown = ShuffleDeck.JUST_ADDED) }
        for (order in listOf(Order.SHUFFLE, Order.NEW_OFTEN)) {
            photos.replaceAll { id, p -> p.copy(shown = false, lastShown = if (id.startsWith("added")) ShuffleDeck.JUST_ADDED else 0) }
            val list = play(100, Taste(order)).map { it.startsWith("added") }
            assertTrue("${list.count { it }} of 100", list.count { it } in 15..40)
            var row = 0
            assertTrue(list.maxOf { row = if (it) row + 1 else 0; row } <= 2)
        }
    }

    @Test fun `favorites and memories come up more often, but not again and again`() {
        family()
        photos.replaceAll { id, p -> p.copy(favorite = id.startsWith("old3-") || id.startsWith("old9-")) }
        val list = play(6000, Taste(favorites = true))
        val times = list.groupingBy { it }.eachCount()
        assertTrue("${times["old3-1"]} and ${times["old20-1"]}", times.filterKeys { photos.getValue(it).favorite }.values.average() > 1.5 * times.filterKeys { !photos.getValue(it).favorite }.values.average())
        assertTrue(shortestGap(list) >= 500)

        photos.replaceAll { _, p -> p.copy(shown = false, lastShown = 0, favorite = false) }
        repeat(3) { add("memory$it", taken = at(LocalDate.of(2019 + it, 7, 1))) }
        val that = play(1000, Taste(onThisDay = true))
        assertTrue("early", that.take(80).count { it.startsWith("memory") } == 3)
        assertTrue(shortestGap(that) >= 700)
    }

    @Test fun `small albums go around evenly`() {
        repeat(12) { add("$it", taken = (1 + it) * 100 * day) }
        for (order in listOf(Order.SHUFFLE, Order.NEW_OFTEN)) {
            forget()
            val list = play(240, Taste(order, favorites = true, onThisDay = true))
            assertEquals(12, list.toSet().size)
            assertTrue("$order ${shortestGap(list)}", shortestGap(list) >= 5)
        }
    }
}
