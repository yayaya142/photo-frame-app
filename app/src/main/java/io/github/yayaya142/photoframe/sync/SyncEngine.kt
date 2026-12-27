package io.github.yayaya142.photoframe.sync

import android.content.Context
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.StatFs
import io.github.yayaya142.photoframe.R
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.data.Prefs
import io.github.yayaya142.photoframe.data.ShuffleDeck
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.google.AccountClient
import io.github.yayaya142.photoframe.google.AccountException
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.google.AlbumFormatException
import io.github.yayaya142.photoframe.google.AlbumLink
import io.github.yayaya142.photoframe.google.AlbumSnapshot
import io.github.yayaya142.photoframe.google.AlbumUnavailableException
import io.github.yayaya142.photoframe.google.NotAlbumLinkException
import io.github.yayaya142.photoframe.local.LocalAlbums
import io.github.yayaya142.photoframe.local.PickedPhotos
import io.github.yayaya142.photoframe.network.NetworkException
import io.github.yayaya142.photoframe.network.NetworkLogin
import io.github.yayaya142.photoframe.network.NetworkPhotos
import io.github.yayaya142.photoframe.show.Images
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface SyncState {
    data object Idle : SyncState
    data class Listing(val found: Int) : SyncState
    data class Downloading(val done: Int, val total: Int) : SyncState
}

/** Opens a photo for download: its length (-1 when unknown) and its bytes. */
fun interface PhotoDownload {
    fun open(url: String, use: (Long, InputStream) -> Unit)
}

class SyncEngine(
    private val context: Context,
    private val prefs: Prefs,
    private val repo: PhotoRepository,
    /** Outlives every screen, so closing the settings does not cut a download. */
    private val scope: CoroutineScope,
    private val client: AlbumClient = AlbumClient(),
    private val download: PhotoDownload = HttpDownload(),
    private val freeBytes: () -> Long = { StatFs(repo.dir.path).availableBytes },
    private val now: () -> Long = System::currentTimeMillis,
    private val account: () -> AccountClient? = { null },
    private val network: () -> NetworkPhotos? = { null },
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state
    private val _arrived = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    /** How many new photos a sync brought to an album that was already on display. */
    val arrived: SharedFlow<Int> = _arrived
    private var added = 0
    private var job: Job? = null

    /** Starts a sync in the background unless one is already running. */
    @Synchronized
    fun request(byUser: Boolean = false): Job {
        job?.takeIf { it.isActive }?.let { return it }
        return scope.launch { sync(byUser) }.also { job = it }
    }

    /** For the running slideshow: fetches photos that wait for room, without listing the album. */
    @Synchronized
    fun requestTopUp() {
        if (job?.isActive == true || !prefs.sourceType.synced || !addressesValid()) return
        job = scope.launch {
            val error = mutex.withLock { runCatchingSync { download() } }
            if (error == SyncError.STORAGE) prefs.lastSyncError = error.name
        }
    }

    fun isDue(everyMs: Long): Boolean {
        // Google limits how often an account's albums may be read, so large ones are read less often.
        val least = if (prefs.sourceType != SourceType.ACCOUNT) 0 else context.app.accountStore.lastListRequests * DAY_MS / AccountClient.REQUESTS_A_DAY
        return now() - prefs.lastSyncTry !in 0 until maxOf(everyMs, least)
    }

    /** Addresses of an account's photos stop working after an hour; those of a shared album do not. */
    private var listedAt = 0L
    private fun addressesValid() = prefs.sourceType != SourceType.ACCOUNT || now() - listedAt in 0 until ADDRESSES_VALID_MS

    /** Returns null when everything went well. */
    suspend fun sync(byUser: Boolean = false): SyncError? = mutex.withLock {
        val source = prefs.source ?: return null
        if (source.type == SourceType.PICKED) return finishPicked()
        prefs.lastSyncTry = now()
        added = 0
        var listError: SyncError? = null
        val failure = runCatchingSync {
            listError = list(source, byUser)
            var error = download()
            // A large album takes longer than its addresses last: read it again and go on.
            var rounds = 0
            while (error == null && listError == null && !addressesValid() && source.type == SourceType.ACCOUNT && missing().isNotEmpty() && ++rounds < MAX_ROUNDS) {
                listError = list(source, byUser)
                val before = missing().size
                error = download()
                if (missing().size == before) break
            }
            error
        }
        val error = failure ?: listError
        if (prefs.source?.key == source.key) {
            prefs.lastSyncError = error?.name.orEmpty()
            if (error == null) prefs.lastSyncOk = now()
            if (added > 0 && source.type.synced) _arrived.tryEmit(added)
        }
        error
    }

    private suspend fun runCatchingSync(block: suspend () -> SyncError?): SyncError? = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorOf(e)
        } finally {
            _state.value = SyncState.Idle
        }
    }

    private fun errorOf(e: Exception): SyncError = when (e) {
        is AccountException -> when (e.reason) {
            AccountException.Reason.NOT_APPROVED -> SyncError.NOT_APPROVED
            AccountException.Reason.NO_ALBUMS -> SyncError.NO_ALBUMS
            else -> SyncError.SIGN_IN
        }
        is NetworkException -> when (e.reason) {
            NetworkException.Reason.UNREACHABLE -> SyncError.NET_UNREACHABLE
            NetworkException.Reason.DENIED -> SyncError.NET_DENIED
            NetworkException.Reason.MISSING -> SyncError.NET_MISSING
        }
        is AlbumUnavailableException -> if (e.status in 400..499 && e.status != 429) SyncError.UNAVAILABLE else SyncError.OFFLINE
        is NotAlbumLinkException -> SyncError.UNAVAILABLE
        is AlbumFormatException -> SyncError.FORMAT
        is SecurityException -> SyncError.PERMISSION
        is IOException -> if (isOnline()) SyncError.UNKNOWN else SyncError.OFFLINE
        else -> SyncError.UNKNOWN
    }

    private suspend fun list(source: Source, byUser: Boolean): SyncError? {
        _state.value = SyncState.Listing(0)
        if (!source.type.synced) return listLocal(source)
        val album = read(source) { _state.value = SyncState.Listing(it) }
        val since = prefs.pendingRemoval.toLongOrNull() ?: 0L
        val confirmed = since > 0 && (byUser || now() - since >= CONFIRM_REMOVAL_AFTER_MS)
        val plan = SyncPlanner.plan(repo.all(), album, confirmed)
        val known = repo.all().size
        if (!repo.apply(source, plan.upserts, plan.removals)) return null
        if (known > 0) added += plan.upserts.count { it.lastShown == ShuffleDeck.JUST_ADDED && it.file == null }
        if (plan.heldRemoval) { if (since == 0L) prefs.pendingRemoval = now().toString() }
        else if (album.complete) prefs.pendingRemoval = ""
        if (album.title != null && album.title != source.title && prefs.source?.key == source.key) {
            prefs.source = source.copy(title = album.title)
        }
        return plan.error
    }

    private suspend fun read(source: Source, login: NetworkLogin? = null, onProgress: (Int) -> Unit): AlbumSnapshot {
        if (source.type == SourceType.NETWORK) return networkPhotos().list(login, repo, onProgress)
        if (source.type == SourceType.GOOGLE) return client.fetch(source.value, onProgress)
        val account = account() ?: throw AccountException(AccountException.Reason.SIGN_IN_AGAIN)
        val album = account.fetch(context.getString(R.string.app_name), onProgress)
        listedAt = now()
        // Addresses change with every reading; only photos that still have to be downloaded need a new one.
        val saved = repo.all().filter { it.file != null }.associateBy { it.id }
        return album.copy(photos = album.photos.map { p -> saved[p.id]?.let { p.copy(url = it.url) } ?: p })
    }

    private fun networkPhotos() = network() ?: throw NetworkException(NetworkException.Reason.UNREACHABLE)

    private fun listLocal(source: Source): SyncError? {
        val found = LocalAlbums.list(context, source, repo.all().associateBy { it.id })
        // An empty answer usually means a removed card or a lost permission, not an empty album.
        if (found.isEmpty()) return if (LocalAlbums.hasAccess(context, source)) SyncError.EMPTY else SyncError.PERMISSION
        val existing = repo.all().associateBy { it.id }
        val ids = found.mapTo(HashSet()) { it.id }
        repo.apply(source, found.filter { existing[it.id] != it }
            .map { if (it.id in existing) it else it.copy(lastShown = ShuffleDeck.JUST_ADDED) }, existing.keys - ids)
        return null
    }

    /**
     * Reads an album the user just picked. The current source is replaced only after the new one
     * was read successfully, so a wrong link never costs the photos that already work.
     */
    suspend fun connect(source: Source, login: NetworkLogin? = null): Source {
        // The old source may be in the middle of thousands of downloads. Do not wait for those.
        synchronized(this) { job?.cancel() }
        return mutex.withLock { connectLocked(source, login) }.also { requestTopUp() }
    }

    private suspend fun connectLocked(source: Source, login: NetworkLogin?): Source =
        withContext(Dispatchers.IO) {
            try {
                _state.value = SyncState.Listing(0)
                val ready: Source
                val photos: List<Photo>
                if (source.type == SourceType.ACCOUNT || source.type == SourceType.NETWORK) {
                    val album = read(source, login) { _state.value = SyncState.Listing(it) }
                    if (album.photos.isEmpty()) throw EmptyAlbumException()
                    ready = source.copy(title = album.title ?: source.title)
                    photos = with(SyncPlanner) { album.photos.map { it.toPhoto() } }
                } else if (source.type == SourceType.GOOGLE) {
                    val link = AlbumLink.extract(source.value) ?: throw NotAlbumLinkException()
                    val album = client.fetch(link) { _state.value = SyncState.Listing(it) }
                    if (album.photos.isEmpty()) throw EmptyAlbumException()
                    ready = Source(SourceType.GOOGLE, link, album.title.orEmpty())
                    photos = with(SyncPlanner) { album.photos.map { it.toPhoto() } }
                } else {
                    ready = source
                    photos = LocalAlbums.list(context, source, emptyMap())
                    if (photos.isEmpty()) throw EmptyAlbumException()
                }
                repo.switchTo(ready, photos)
                // A password is kept only for the folder that is in use.
                if (source.type != SourceType.NETWORK) context.app.networkStore.login = null else if (login != null) context.app.networkStore.login = login
                prefs.lastSyncError = ""
                prefs.lastSyncTry = now()
                prefs.lastSyncOk = now()
                ready
            } finally {
                _state.value = SyncState.Idle
            }
        }

    /** This source changes only by hand; all there is to do is to finish copying that was cut off. */
    private suspend fun finishPicked(): SyncError? {
        prefs.lastSyncTry = now()
        val waiting = PickedPhotos.waiting(context).ifEmpty { return null }
        return try {
            withContext(Dispatchers.IO) { copyPicked(waiting) }
            null
        } catch (e: IOException) {
            describe(e)
        } catch (e: SecurityException) {
            describe(e)
        }
    }

    /** Forgets all picked photos, to start over. */
    suspend fun clearPicked() {
        synchronized(this) { job?.cancel() }
        mutex.withLock {
            withContext(Dispatchers.IO) {
                PickedPhotos.waiting(context).forEach { PickedPhotos.letGo(context, it) }
                if (prefs.sourceType != SourceType.PICKED) return@withContext
                repo.remove(repo.all().map { it.id })
                prefs.source = null
            }
        }
    }

    /**
     * Copies photos the user picked, and makes them the source if they are not yet. The first one
     * that was copied replaces the old source, so a failure costs nothing.
     * @return how many were copied or were already there
     */
    fun addPicked(uris: List<Uri>): Deferred<Int> {
        PickedPhotos.hold(context, uris)
        return synchronized(this) {
            job?.takeIf { prefs.sourceType != SourceType.PICKED }?.cancel()
            scope.async(Dispatchers.IO) { mutex.withLock { copyPicked(uris) } }.also { job = it }
        }
    }

    private suspend fun copyPicked(uris: List<Uri>): Int {
        val edge = Images.cacheEdge(context)
        var saved = 0
        var failure: Exception? = null
        val later = ArrayList<Uri>()
        try {
            uris.forEachIndexed { i, uri ->
                currentCoroutineContext().ensureActive()
                _state.value = SyncState.Downloading(i, uris.size)
                if (freeBytes() < KEEP_FREE_BYTES) throw NoSpaceException()
                try {
                    val copy = PickedPhotos.copy(context, uri, edge)
                    try {
                        val source = PickedPhotos.source
                        if (prefs.source?.key != source.key) { repo.switchTo(source, listOf(copy.photo)); context.app.networkStore.login = null }
                        else if (repo.get(copy.photo.id) == null) repo.apply(source, listOf(copy.photo.copy(lastShown = ShuffleDeck.JUST_ADDED)), emptyList())
                        if (repo.get(copy.photo.id)?.file == null) copy.file.inputStream().use { repo.store(copy.photo, it, copy.file.length(), Images::isImage) }
                        repo.setHidden(listOf(copy.photo.id), false) // Picked again: it is wanted again.
                        saved++
                    } finally {
                        copy.file.delete()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { // Whatever another app's provider throws.
                    failure = e // One photo that cannot be read must not cost the others.
                    // Without internet a photo in the cloud keeps its access and waits for the next sync.
                    if (e !is ImageDecoder.DecodeException && !isOnline()) { later += uri; return@forEachIndexed }
                }
                PickedPhotos.letGo(context, uri)
            }
        } catch (e: NoSpaceException) {
            if (saved == 0) throw e
            prefs.lastSyncError = SyncError.STORAGE.name
            return saved
        } finally {
            _state.value = SyncState.Idle
        }
        // Nothing continues by itself before there is a first photo.
        if (prefs.sourceType != SourceType.PICKED) later.forEach { PickedPhotos.letGo(context, it) }
        if (saved == 0) throw failure ?: EmptyAlbumException()
        prefs.lastSyncError = if (later.isEmpty()) "" else SyncError.OFFLINE.name
        prefs.lastSyncOk = now()
        return saved
    }

    fun describe(e: Exception): SyncError = when (e) { is EmptyAlbumException -> SyncError.EMPTY; is NoSpaceException -> SyncError.STORAGE; else -> errorOf(e) }

    /** Room for photos: the user's limit, or less when the device itself is nearly full. */
    private fun limitBytes(): Long {
        val used = repo.all().sumOf { it.bytes }
        return minOf(prefs.cacheMb * MB, used + freeBytes() - KEEP_FREE_BYTES).coerceAtLeast(0)
    }

    private fun missing() = repo.all().filter { !it.hidden && it.file == null }

    private suspend fun download(): SyncError? {
        if (!prefs.sourceType.synced) return null
        repo.cleanFiles()
        SyncPlanner.trim(repo.all(), limitBytes()).forEach { repo.dropFile(it.id) }

        val missing = missing().shuffled().sortedBy { it.shown }
        if (missing.isEmpty()) return null
        val edge = Images.cacheEdge(context)
        val queue = ArrayDeque(missing)
        val done = AtomicInteger()
        val failuresInARow = AtomicInteger()
        var full = false
        var lastFailure: SyncError? = null
        val fromNetwork = prefs.sourceType == SourceType.NETWORK
        try { coroutineScope {
            List(PARALLEL) {
                async {
                    while (isActive && !full && addressesValid() && failuresInARow.get() < GIVE_UP_AFTER) {
                        val photo = synchronized(queue) { queue.removeFirstOrNull() } ?: break
                        if (!makeRoom(photo)) { full = true; break }
                        try {
                            if (fromNetwork) networkPhotos().download(photo, edge, repo)
                            else download.open("${photo.url}=w$edge-h$edge") { length, input ->
                                repo.store(photo, input, length, Images::isImage)
                            }
                            failuresInARow.set(0)
                            _state.value = SyncState.Downloading(done.incrementAndGet(), missing.size)
                        } catch (e: IOException) {
                            // One broken photo must not stop the rest; a dead connection should.
                            failuresInARow.incrementAndGet()
                            lastFailure = errorOf(e).let { if (it == SyncError.UNAVAILABLE) SyncError.UNKNOWN else it }
                        }
                    }
                }
            }.awaitAll()
        } } finally { if (fromNetwork) networkPhotos().close() }
        if (full && repo.stats().ready == 0) return SyncError.STORAGE
        return if (failuresInARow.get() >= GIVE_UP_AFTER || repo.stats().ready == 0) lastFailure else null
    }

    private fun makeRoom(photo: Photo): Boolean = synchronized(this) {
        val all = repo.all()
        val known = all.filter { it.bytes > 0 }
        val guess = if (known.isEmpty()) 600_000L else known.sumOf { it.bytes } / known.size
        val limit = limitBytes()
        // When the limit is reached only photos that wait for their first showing are worth a swap.
        val victims = SyncPlanner.victims(all, limit, guess * PARALLEL) ?: return false
        if (victims.isNotEmpty() && photo.shown) return false
        victims.forEach { repo.dropFile(it.id) }
        true
    }

    fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        const val MB = 1024L * 1024
        const val CONFIRM_REMOVAL_AFTER_MS = 30 * 60_000L
        private const val KEEP_FREE_BYTES = 400 * MB
        private const val PARALLEL = 3
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val ADDRESSES_VALID_MS = 50 * 60_000L
        private const val MAX_ROUNDS = 8
        private const val GIVE_UP_AFTER = 6
    }
}

class NoSpaceException : IOException("Not enough free space")

class EmptyAlbumException : IOException("Album has no photos")

/** @param token for photos that Google gives only to a signed-in frame. Sent to Google's photo servers alone. */
class HttpDownload(private val token: () -> String? = { null }) : PhotoDownload {
    private val host = Regex("""lh\d+\.googleusercontent\.com""")
    @Volatile private var signed = false

    override fun open(url: String, use: (Long, InputStream) -> Unit) {
        try {
            open(url, if (signed) runCatching(token).getOrNull() else null, use)
        } catch (e: AlbumUnavailableException) {
            val key = if (signed || e.status != 401 && e.status != 403) null else runCatching(token).getOrNull()
            open(url, key ?: throw e, use)
            signed = true
        }
    }

    private fun open(url: String, key: String?, use: (Long, InputStream) -> Unit) {
        val address = URL(url)
        if (address.protocol != "https" || !host.matches(address.host)) throw IOException("Unexpected photo host")
        val c = address.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.useCaches = false
            c.instanceFollowRedirects = false
            if (key != null) c.setRequestProperty("Authorization", "Bearer $key")
            if (c.responseCode != 200) throw AlbumUnavailableException(c.responseCode)
            use(if (c.contentEncoding == null) c.contentLengthLong else -1, c.inputStream)
        } finally {
            c.disconnect()
        }
    }
}
