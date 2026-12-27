package io.github.yayaya142.photoframe

import android.app.Application
import android.content.Context
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.data.Prefs
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.sync.HttpDownload
import io.github.yayaya142.photoframe.sync.PhotoDownload
import io.github.yayaya142.photoframe.sync.SyncEngine
import io.github.yayaya142.photoframe.ui.Ambience
import io.github.yayaya142.photoframe.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs by lazy { Prefs(this) }
    val repo by lazy { PhotoRepository(this, prefs) }
    val sync by lazy { SyncEngine(this, prefs, repo, scope, albumClient, photoDownload) }

    /** Replaced by tests before the first use of [sync], so they never touch the network. */
    internal var albumClient = AlbumClient()
    internal var photoDownload: PhotoDownload = HttpDownload

    /** Colors of the screens, from the photo that was shown last. */
    @Volatile var ambience: Ambience? = null

    val updater by lazy { Updater(this, prefs) }
}

val Context.app: App get() = applicationContext as App
