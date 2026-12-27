package io.github.yayaya142.photoframe.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import io.github.yayaya142.photoframe.data.Photo
import io.github.yayaya142.photoframe.data.PhotoRepository
import io.github.yayaya142.photoframe.data.Prefs
import io.github.yayaya142.photoframe.data.ShuffleDeck
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.google.AlbumClient
import io.github.yayaya142.photoframe.google.AlbumFormatException
import io.github.yayaya142.photoframe.google.AlbumLink
import io.github.yayaya142.photoframe.google.AlbumUnavailableException
import io.github.yayaya142.photoframe.google.NotAlbumLinkException
import io.github.yayaya142.photoframe.local.LocalAlbums
import io.github.yayaya142.photoframe.show.Images
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val download: PhotoDownload = HttpDownload,
    private val freeBytes: () -> Long = { StatFs(repo.dir.path).availableBytes },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state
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
        if (job?.isActive == true || prefs.sourceType != SourceType.GOOGLE) return
        job = scope.launch {
            val error = mutex.withLock { runCatchingSync { download() } }
            if (error == SyncError.STORAGE) prefs.lastSyncError = error.name
        }
    }

    fun isDue(everyMs: Long): Boolean = now() - prefs.lastSyncTry !in 0 until everyMs

    /** Returns null when everything went well. */
    suspend fun sync(byUser: Boolean = false): SyncError? = mutex.withLock {
        val source = prefs.source ?: return null
        prefs.lastSyncTry = now()
        var listError: SyncError? = null
        val failure = runCatchingSync {
            listError = list(source, byUser)
            download()
        }
        val error = failure ?: listError
        if (prefs.source?.key == source.key) {
            prefs.lastSyncError = error?.name.orEmpty()
            if (error == null) prefs.lastSyncOk = now()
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
        is AlbumUnavailableException -> if (e.status in 400..499 && e.status != 429) SyncError.UNAVAILABLE else SyncError.OFFLINE
        is NotAlbumLinkException -> SyncError.UNAVAILABLE
        is AlbumFormatException -> SyncError.FORMAT
        is SecurityException -> SyncError.PERMISSION
        is IOException -> if (isOnline()) SyncError.UNKNOWN else SyncError.OFFLINE
        else -> SyncError.UNKNOWN
    }

    private suspend fun list(source: Source, byUser: Boolean): SyncError? {
        _state.value = SyncState.Listing(0)
        if (source.type != SourceType.GOOGLE) return listLocal(source)
        val album = client.fetch(source.value) { _state.value = SyncState.Listing(it) }
        val since = prefs.pendingRemoval.toLongOrNull() ?: 0L
        val confirmed = since > 0 && (byUser || now() - since >= CONFIRM_REMOVAL_AFTER_MS)
        val plan = SyncPlanner.plan(repo.all(), album, confirmed)
        if (!repo.apply(source, plan.upserts, plan.removals)) return null
        if (plan.heldRemoval) { if (since == 0L) prefs.pendingRemoval = now().toString() }
        else if (album.complete) prefs.pendingRemoval = ""
        if (album.title != null && album.title != source.title && prefs.source?.key == source.key) {
            prefs.source = source.copy(title = album.title)
        }
        return plan.error
    }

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
    suspend fun connect(source: Source): Source {
        // The old source may be in the middle of thousands of downloads. Do not wait for those.
        synchronized(this) { job?.cancel() }
        return mutex.withLock { connectLocked(source) }.also { requestTopUp() }
    }

    private suspend fun connectLocked(source: Source): Source =
        withContext(Dispatchers.IO) {
            try {
                _state.value = SyncState.Listing(0)
                val ready: Source
                val photos: List<Photo>
                if (source.type == SourceType.GOOGLE) {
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
                prefs.lastSyncError = ""
                prefs.lastSyncTry = now()
                prefs.lastSyncOk = now()
                ready
            } finally {
                _state.value = SyncState.Idle
            }
        }

    fun describe(e: Exception): SyncError = if (e is EmptyAlbumException) SyncError.EMPTY else errorOf(e)

    /** Room for photos: the user's limit, or less when the device itself is nearly full. */
    private fun limitBytes(): Long {
        val used = repo.all().sumOf { it.bytes }
        return minOf(prefs.cacheMb * MB, used + freeBytes() - KEEP_FREE_BYTES).coerceAtLeast(0)
    }

    private suspend fun download(): SyncError? {
        if (prefs.sourceType != SourceType.GOOGLE) return null
        repo.cleanFiles()
        SyncPlanner.trim(repo.all(), limitBytes()).forEach { repo.dropFile(it.id) }

        val missing = repo.all().filter { !it.hidden && it.file == null }.shuffled().sortedBy { it.shown }
        if (missing.isEmpty()) return null
        val edge = Images.cacheEdge(context)
        val queue = ArrayDeque(missing)
        val done = AtomicInteger()
        val failuresInARow = AtomicInteger()
        var full = false
        var lastFailure: SyncError? = null
        coroutineScope {
            List(PARALLEL) {
                async {
                    while (isActive && !full && failuresInARow.get() < GIVE_UP_AFTER) {
                        val photo = synchronized(queue) { queue.removeFirstOrNull() } ?: break
                        if (!makeRoom(photo)) { full = true; break }
                        try {
                            download.open("${photo.url}=w$edge-h$edge") { length, input ->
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
        }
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
        private const val GIVE_UP_AFTER = 6
    }
}

class EmptyAlbumException : IOException("Album has no photos")

object HttpDownload : PhotoDownload {
    private val host = Regex("""lh\d+\.googleusercontent\.com""")

    override fun open(url: String, use: (Long, InputStream) -> Unit) {
        val address = URL(url)
        if (address.protocol != "https" || !host.matches(address.host)) throw IOException("Unexpected photo host")
        val c = address.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.useCaches = false
            c.instanceFollowRedirects = false
            if (c.responseCode != 200) throw AlbumUnavailableException(c.responseCode)
            use(if (c.contentEncoding == null) c.contentLengthLong else -1, c.inputStream)
        } finally {
            c.disconnect()
        }
    }
}
