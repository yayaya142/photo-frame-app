package io.github.yayaya142.photoframe

import android.app.Activity
import android.graphics.Bitmap
import android.view.View
import android.widget.ScrollView
import io.github.yayaya142.photoframe.data.ClockSize
import io.github.yayaya142.photoframe.data.FitMode
import io.github.yayaya142.photoframe.data.NightMode
import io.github.yayaya142.photoframe.show.SlideshowActivity
import io.github.yayaya142.photoframe.ui.SettingsActivity
import io.github.yayaya142.photoframe.ui.SetupActivity
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment

/** Writes pictures of every screen when SCREENSHOTS names a folder. */
class ScreenshotTest : ScreenTestBase() {
    private val out = System.getenv("SCREENSHOTS")
    private val sizes = mapOf("land" to "w1280dp-h800dp-land-hdpi", "port" to "w800dp-h1280dp-port-hdpi")

    private fun each(run: (String) -> Unit) {
        assumeTrue(out != null)
        for ((name, size) in sizes) {
            RuntimeEnvironment.setQualifiers("en-$size")
            run(name)
        }
    }

    private fun save(name: String, b: Bitmap) = File(out!!, "$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    private fun save(name: String, a: Activity) = save(name, shot(a.window.decorView))

    @Test fun setup() = each { v ->
        val a = Robolectric.buildActivity(SetupActivity::class.java).setup().visible()
        repeat(60) { pass(50); Thread.sleep(5) }; save("setup-home-$v", a.get())
        tapText(a.get(), R.string.picked_title)
        pass(500); save("setup-pick-$v", a.get())
        tapText(a.get(), R.string.account_offer)
        pass(500); save("setup-account-$v", a.get())
        app.account.useClientFile("""{"installed":{"client_id":"1-x.apps.googleusercontent.com"}}""")
        a.get().onBackPressedDispatcher.onBackPressed()
        tapText(a.get(), R.string.account_offer)
        tapText(a.get(), R.string.account_sign_in)
        waitFor("code") { "ABCD-EFGH" in texts(a.get()) }
        pass(500); save("setup-signin-$v", a.get())
        google.signedIn = true
        waitFor("albums") { app.getString(R.string.account_choose) in texts(a.get()) }
        pass(500); save("setup-albums-$v", a.get())
        a.get().onBackPressedDispatcher.onBackPressed()
        tapText(a.get(), R.string.account_offer)
        pass(300); save("setup-connected-$v", a.get())
        a.get().onBackPressedDispatcher.onBackPressed()
        google.signedIn = false; app.accountStore.signOut(); app.accountStore.clientId = ""
        a.get().onBackPressedDispatcher.onBackPressed()
        tapText(a.get(), R.string.google_title)
        pass(500); save("setup-link-$v", a.get())
        tapText(a.get(), R.string.start_slideshow)
        pass(500); save("setup-error-$v", a.get())
        a.get().onBackPressedDispatcher.onBackPressed()
        tapText(a.get(), R.string.net_title)
        pass(500); save("setup-network-$v", a.get())
        tapText(a.get(), R.string.start_slideshow)
        pass(500); save("setup-network-error-$v", a.get())
        a.get().onBackPressedDispatcher.onBackPressed()
        tapText(a.get(), R.string.device_title)
        pass(500); save("setup-device-$v", a.get())
        a.destroy()
    }

    @Test fun settings() = each { v ->
        configure()
        app.prefs.nightMode = NightMode.CLOCK
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        repeat(70) { pass(50); Thread.sleep(8) }
        val scroll = a.get().findViewById<ScrollView>(R.id.page_scroll)
        save("settings-$v-1", a.get())
        for (i in 2..5) { scroll.scrollBy(0, scroll.height * 9 / 10); pass(100); save("settings-$v-$i", a.get()) }
        a.destroy()
    }

    @Test fun slideshow() = each { v ->
        configure()
        for (fit in FitMode.entries) {
            app.prefs.fit = fit
            app.prefs.clockSize = if (fit == FitMode.FILL) ClockSize.LARGE else ClockSize.MEDIUM
            val a = Robolectric.buildActivity(SlideshowActivity::class.java).setup().visible()
            val c = { a.get().controller!! }
            // Look for a tall photo, which is where the three modes differ.
            waitFor("photo") { c().slides.slide != null }
            var tries = 0
            val land = v.endsWith("land")
            while (tries++ < 20 && c().slides.slide!!.photos[0].let { (it.height > it.width) != land }) {
                val before = c().slides.slide
                c().next()
                waitFor("next") { c().slides.slide !== before }
            }
            repeat(40) { pass(50); a.get().window.decorView.let { d -> shot(d) } }
            save("show-${fit.name.lowercase()}-$v", a.get())
            if (fit == FitMode.PAIR) {
                a.get().window.decorView.findViewById<View>(android.R.id.content)
                c().tap(); repeat(15) { pass(20) }
                save("show-controls-$v", a.get())
            }
            a.pause().stop().destroy()
        }
    }

    @Test fun night() = each { v ->
        configure()
        app.prefs.nightMode = NightMode.CLOCK
        app.prefs.nightStartMin = 0; app.prefs.nightEndMin = 1439
        val a = Robolectric.buildActivity(SlideshowActivity::class.java).setup().visible()
        waitFor("photo") { a.get().controller!!.slides.slide != null }
        pass(2000); save("night-$v", a.get())
        a.destroy()
    }

    @Test fun waiting() = each { v ->
        http.offline = true
        app.repo.switchTo(io.github.yayaya142.photoframe.data.Source(io.github.yayaya142.photoframe.data.SourceType.GOOGLE, FakeAlbum.LINK, ""), emptyList())
        val a = Robolectric.buildActivity(SlideshowActivity::class.java).setup().visible()
        repeat(30) { pass(100); Thread.sleep(10) }
        save("waiting-$v", a.get())
        a.destroy()
    }
}
