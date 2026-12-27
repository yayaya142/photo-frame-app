package io.github.yayaya142.photoframe

import android.app.Application
import android.content.Context
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.data.Prefs
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.google.AccountClient
import io.github.yayaya142.photoframe.google.AccountStore
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.google.JsonHttp
import io.github.yayaya142.photoframe.google.KeystoreVault
import io.github.yayaya142.photoframe.google.PlainJsonHttp
import io.github.yayaya142.photoframe.google.Vault
import io.github.yayaya142.photoframe.network.NetworkOpener
import io.github.yayaya142.photoframe.network.NetworkPhotos
import io.github.yayaya142.photoframe.network.NetworkStore
import io.github.yayaya142.photoframe.network.SmbOpener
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
    val accountStore by lazy { AccountStore(this, vault) }
    val account by lazy { AccountClient(accountStore, accountHttp) }
    val networkStore by lazy { NetworkStore(this, vault) }
    private val network by lazy { NetworkPhotos(this, networkStore, networkOpener) }
    val sync by lazy { SyncEngine(this, prefs, repo, scope, albumClient, photoDownload, account = { account }, network = { network }) }

    /** Replaced by tests before the first use of [sync], so they never touch the network. */
    internal var albumClient = AlbumClient()
    internal var networkOpener: NetworkOpener = SmbOpener
    internal var vault: Vault = KeystoreVault
    internal var accountHttp: JsonHttp = PlainJsonHttp
    internal var photoDownload: PhotoDownload = HttpDownload { if (prefs.sourceType == SourceType.ACCOUNT) account.token() else null }

    /** Colors of the screens, from the photo that was shown last. */
    @Volatile var ambience: Ambience? = null

    /** True once another screen of the app was opened, until the slideshow is back. */
    var leftSlideshow = false

    val updater by lazy { Updater(this, prefs) }
}

val Context.app: App get() = applicationContext as App
