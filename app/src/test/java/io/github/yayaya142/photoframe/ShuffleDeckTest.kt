package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.ShuffleDeck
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
        assertEquals("near", deck.partner(photos.getValue("first"), photos.values, emptySet(), tall)?.id)
        assertEquals("far", deck.partner(photos.getValue("first"), photos.values, setOf("near"), tall)?.id)
        assertNull(deck.partner(photos.getValue("first"), photos.values, setOf("near", "far"), tall))
    }
}
