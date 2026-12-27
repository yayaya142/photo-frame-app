package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.show.Blur
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.system.NightSchedule
import io.github.yayaya142.photoframe.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmallTest {
    @Test fun `night across midnight`() {
        fun night(h: Int) = NightSchedule.isNight(h * 60, 23 * 60, 7 * 60)
        assertTrue(night(23)); assertTrue(night(0)); assertTrue(night(6))
        assertFalse(night(7)); assertFalse(night(12)); assertFalse(night(22))
        assertTrue(NightSchedule.isNight(780, 720, 840))
        assertFalse(NightSchedule.isNight(840, 720, 840))
        assertFalse(NightSchedule.isNight(5, 5, 5))
    }

    @Test fun versions() {
        assertTrue(Updater.isNewer("1.0.1", "1.0.0"))
        assertTrue(Updater.isNewer("1.10.0", "1.9.9"))
        assertTrue(Updater.isNewer("2.0", "1.9.9"))
        assertFalse(Updater.isNewer("1.0.0", "1.0.0"))
        assertFalse(Updater.isNewer("0.9.9", "1.0.0"))
        assertFalse(Updater.isNewer("nonsense", "1.0.0"))
    }

    @Test fun `release answer`() {
        val base = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/v1.2.0/"
        fun json(url: String) = """{"tag_name":"v1.2.0","assets":[{"name":"notes.txt","browser_download_url":"x"},
            {"name":"app.apk","browser_download_url":"$url","digest":"sha256:${"a".repeat(64)}"}]}"""
        val release = Updater.parse(json(base + "app.apk"))!!
        assertEquals("1.2.0", release.version)
        assertEquals("a".repeat(64), release.sha256)
        assertNull("only this project", Updater.parse(json("https://github.com/someone/else/app.apk")))
        assertNull(Updater.parse("""{"tag_name":"v1","assets":[]}"""))
    }

    @Test fun `blur keeps a flat colour and mixes an edge`() {
        val flat = IntArray(400) { 0xFF6496C8.toInt() }
        Blur.apply(flat, 20, 20, 4, 1f)
        assertTrue(flat.all { it == 0xFF6496C8.toInt() })
        val edge = IntArray(400) { if (it % 20 < 10) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Blur.apply(edge, 20, 20, 4, 1f)
        assertTrue((edge[210] and 255) in 60..200)
    }

    @Test fun `how much a photo loses`() {
        assertEquals(0f, Images.cropLoss(1600, 1000, 800, 500), .001f)
        assertEquals(.166f, Images.cropLoss(4000, 3000, 1600, 1000), .01f)
        assertTrue(Images.cropLoss(3000, 4000, 1600, 1000) > .5f)
    }

    @Test fun `accents stay readable for every photo`() {
        for (hue in 0 until 360 step 5) assertTrue("hue $hue", android.graphics.Color.luminance(io.github.yayaya142.photoframe.ui.Ambience.readable(hue.toFloat())) >= .45f)
    }

    @Test fun `the main color of a photo is found`() {
        val sea = IntArray(1000) { if (it % 4 == 0) 0xFF808080.toInt() else 0xFF1060C0.toInt() }
        assertEquals(213f, io.github.yayaya142.photoframe.ui.Ambience.hue(sea)!!, 12f)
        assertEquals(null, io.github.yayaya142.photoframe.ui.Ambience.hue(IntArray(1000) { 0xFF909090.toInt() }))
    }
}
