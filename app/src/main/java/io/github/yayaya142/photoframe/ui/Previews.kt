package io.github.yayaya142.photoframe.ui

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.FitMode
import io.github.yayaya142.photoframe.data.Look
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Transition
import io.github.yayaya142.photoframe.show.Frame
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.show.MiniScreen
import io.github.yayaya142.photoframe.show.Scenes
import io.github.yayaya142.photoframe.show.Slide
import io.github.yayaya142.photoframe.show.SlideshowController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Two photos shaped like the screen and two that are not: enough to show what every option does. */
class Samples(private val fitting: List<Frame>, private val odd: List<Frame>) {
    fun full(i: Int) = Slide(listOf(fitting[i % fitting.size].plain()))

    /** A photo that does not have the shape of the screen, the way [fit] shows it. */
    fun odd(fit: FitMode, i: Int = 0) = Slide(when (fit) {
        FitMode.PAIR -> listOf(odd[i % 2].plain(), odd[(i + 1) % 2].plain())
        FitMode.BLUR -> listOf(odd[i % 2])
        FitMode.FILL -> listOf(odd[i % 2].plain())
    })

    private fun Frame.plain() = Frame(photo, bitmap, null)

    companion object {
        private const val EDGE = 900

        /** The user's own photos, [first] before all others. Painted scenes fill in for missing ones. */
        suspend fun load(activity: Activity, first: String?): Samples = withContext(Dispatchers.IO) {
            val wide = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val ready = if (activity.app.prefs.source == null) emptyList()
            else activity.app.repo.all().filter { it.ready }.shuffled().sortedBy { it.id != first }
            fun pick(sameShape: Boolean): List<Frame> {
                val found = ArrayList<Frame>()
                for (p in ready.filter { it.width > 0 && it.height > 0 && ((it.width >= it.height) == wide) == sameShape }.take(5)) {
                    if (found.size == 2) break
                    runCatching { frame(p, Images.small(activity, activity.app.repo, p, EDGE, Images.hardware)) { Images.small(activity, activity.app.repo, p, 96) } }.getOrNull()?.let(found::add)
                }
                var i = if (sameShape) 0 else 1
                while (found.size < 2) { found += scene(i, wide == sameShape); i += 2 }
                return found
            }
            Samples(pick(true), pick(false))
        }

        /** For the first setup, when there is nothing but painted scenes. */
        suspend fun scenes(wide: Boolean): Samples = withContext(Dispatchers.Default) {
            Samples(List(Scenes.count) { scene(it, wide) }, List(2) { scene(it, !wide) })
        }

        private fun scene(i: Int, wide: Boolean): Frame {
            val b = if (wide) Scenes.paint(i, 960, 640) else Scenes.paint(i, 640, 900)
            return frame(Photo("scene$i", "", b.width, b.height, 0L, null), b) { Bitmap.createScaledBitmap(b, b.width / 9, b.height / 9, true).copy(Bitmap.Config.ARGB_8888, true) }
        }

        private fun frame(photo: Photo, bitmap: Bitmap, small: () -> Bitmap) = Frame(photo, bitmap, Images.blurred(small()))
    }
}

/** Keeps all the small screens of a page filled and moving. */
class Previews(private val activity: Activity) {
    private class Item(val screen: MiniScreen, val look: () -> Look, val still: ((Samples) -> Slide)?, val play: ((MiniScreen, Samples, Int) -> Unit)?)

    private val items = ArrayList<Item>()
    private var samples: Samples? = null
    private var round = 0
    private val visible = Rect()

    /** A preview that stands still. */
    fun still(radius: Float, look: () -> Look, slide: (Samples) -> Slide): MiniScreen = add(Item(MiniScreen(activity, radius), look, slide, null))

    /** A preview that changes photo again and again. [play] gets a running number. */
    fun moving(radius: Float, look: () -> Look, play: (MiniScreen, Samples, Int) -> Unit): MiniScreen = add(Item(MiniScreen(activity, radius), look, null, play))

    private fun add(item: Item): MiniScreen {
        items += item
        item.screen.look(item.look())
        return item.screen
    }

    fun fill(samples: Samples) {
        this.samples = samples
        for (it in items) {
            it.still?.let { slide -> it.screen.show(slide(samples)) }
            it.play?.invoke(it.screen, samples, 0)
            it.screen.alpha = 0f
            it.screen.animate().alpha(1f).setDuration(350)
        }
    }

    /** After a setting was changed: every preview takes it over at once. */
    fun refresh() = items.forEach { it.screen.look(it.look()) }

    /** Waits a little and moves on. Previews that are scrolled away rest. */
    suspend fun step() {
        delay(PACE_MS)
        val s = samples ?: return
        round++
        for (it in items) if (it.play != null && it.screen.isShown && it.screen.getGlobalVisibleRect(visible)) it.play.invoke(it.screen, s, round)
        items.forEach { it.screen.overlay.refresh() }
    }

    companion object {
        const val PACE_MS = 3_200L
        /** "Surprise" really is one after the other. */
        fun Transition.resolve(round: Int) = if (this == Transition.RANDOM) SlideshowController.RANDOM_CHOICES[round % SlideshowController.RANDOM_CHOICES.size] else this
    }
}
