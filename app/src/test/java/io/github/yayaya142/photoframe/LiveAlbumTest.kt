package io.github.yayaya142.photoframe

import androidx.test.core.app.ApplicationProvider
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.show.Images
import io.github.yayaya142.photoframe.sync.HttpDownload
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Reads real albums. Runs only by hand: ALBUM_LINKS=/path/to/file ./gradlew testDebugUnitTest --tests '*LiveAlbumTest'
 * The file holds one link per line, stays outside the repository, and its content is never printed.
 */
@RunWith(RobolectricTestRunner::class)
class LiveAlbumTest {
    @Test fun `real albums`() {
        val file = System.getenv("ALBUM_LINKS")?.let(::File)
        assumeTrue(file != null)
        val app = ApplicationProvider.getApplicationContext<App>()
        file!!.readLines().filter { it.isNotBlank() }.forEachIndexed { i, link ->
            val album = runBlocking { AlbumClient().fetch(link) }
            println("album $i: photos ${album.photos.size}, videos ${album.videoCount}, items ${album.itemCount}, reported ${album.reportedCount}, complete ${album.complete}, titled ${album.title != null}")
            assertTrue(album.complete)
            assertEquals(album.reportedCount, album.itemCount)
            for (p in album.photos.shuffled().take(3)) HttpDownload().open("${p.url}=w1920-h1920") { length, input ->
                val f = File(app.cacheDir, "p").apply { outputStream().use { input.copyTo(it) } }
                assertTrue(length < 0 || length == f.length())
                assertTrue(Images.isImage(f))
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.path, o)
                println("  photo ${p.width}x${p.height} arrived as ${o.outWidth}x${o.outHeight}, ${f.length() / 1024} KB, date known ${p.takenAt > 0}")
                assertTrue(maxOf(o.outWidth, o.outHeight) <= 1920)
            }
        }
    }
}
