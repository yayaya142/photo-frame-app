package io.github.yayaya142.photoframe

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.sync.PhotoDownload
import java.io.File
import java.time.Duration
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
abstract class ScreenTestBase {
    protected val app: App = ApplicationProvider.getApplicationContext()
    protected val http = FakeHttp(24)
    protected val google = FakeAccount()

    @Before fun prepare() {
        ShadowLog.clear()
        Images.hardware = false
        ShadowStatFs.registerStats(app.filesDir.path, 8_000_000, 6_000_000, 6_000_000)
        ShadowStatFs.registerStats(app.repo.dir.path, 8_000_000, 6_000_000, 6_000_000)
        File(app.cacheDir, "warm.jpg").apply { writeBytes(Painted.jpeg(1, 16, 16)) }.let { check(Images.isImage(it)) }
        app.albumClient = AlbumClient(http, 0)
        app.accountHttp = google
        app.vault = object : io.github.yayaya142.photoframe.google.Vault { // The keystore needs a real device.
            override fun lock(text: String) = "locked:" + text.reversed()
            override fun open(locked: String) = locked.removePrefix("locked:").reversed()
        }
        app.photoDownload = PhotoDownload { url, use ->
            val i = url.substringAfter("Fake_").substringBefore("x").toInt()
            val bytes = photo(i)
            use(bytes.size.toLong(), bytes.inputStream())
        }
    }

    protected fun photo(i: Int) = if (i % 3 == 0) Painted.jpeg(i, 900, 1200) else Painted.jpeg(i, 1280, if (i % 2 == 0) 960 else 720)

    /** A frame that was set up earlier and has photos on the device. */
    protected fun configure(count: Int = 24) {
        app.repo.switchTo(Source(SourceType.GOOGLE, FakeAlbum.LINK, "Family"), (0 until count).map {
            Photo(FakeAlbum.id(it), FakeAlbum.url(it), if (it % 3 == 0) 3000 else 4000, if (it % 3 == 0) 4000 else 3000, 1_500_000_000_000L + it * 40 * 86_400_000L, 7_200_000)
        })
        for (p in app.repo.all()) photo(p.id.substringAfter('_').toInt()).let { b -> app.repo.store(p, b.inputStream(), b.size.toLong(), Images::isImage) }
        app.prefs.lastSyncOk = System.currentTimeMillis()
        app.prefs.lastSyncTry = System.currentTimeMillis()
        app.prefs.hintShown = true
    }

    /** Lets both the main thread (virtual time) and the background threads (real time) work. */
    protected fun waitFor(what: String, seconds: Int = 20, done: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!done()) {
            check(System.nanoTime() < end) { "Timed out waiting for $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
    }

    protected fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    protected fun texts(activity: Activity): List<String> = ArrayList<String>().also { out ->
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && v.text.isNotEmpty()) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
    }

    protected fun find(activity: Activity, match: (View) -> Boolean): View? {
        fun walk(v: View): View? {
            if (v.visibility != View.VISIBLE) return null
            if (match(v)) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        return walk(activity.window.decorView)
    }

    protected fun tapText(activity: Activity, text: Int) {
        val label = activity.getString(text)
        var v = find(activity) { it is TextView && it.text.toString() == label } ?: error("No “$label” in ${texts(activity)}")
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
    }

    protected fun shot(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
}
