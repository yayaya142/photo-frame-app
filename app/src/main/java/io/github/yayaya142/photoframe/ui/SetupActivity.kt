package io.github.yayaya142.photoframe.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.InputType
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.yayaya142.photoframe.R
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.data.Look
import io.github.yayaya142.photoframe.data.Source
import io.github.yayaya142.photoframe.data.SourceType
import io.github.yayaya142.photoframe.data.Transition
import io.github.yayaya142.photoframe.google.AlbumLink
import io.github.yayaya142.photoframe.local.DeviceAlbum
import io.github.yayaya142.photoframe.local.LocalAlbums
import io.github.yayaya142.photoframe.local.PhotoAccess
import io.github.yayaya142.photoframe.show.MiniScreen
import io.github.yayaya142.photoframe.show.SlideshowActivity
import io.github.yayaya142.photoframe.sync.SyncError
import io.github.yayaya142.photoframe.sync.SyncState
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Choosing where the photos come from: on the first run, from the settings, or by sharing a link. */
class SetupActivity : ComponentActivity() {
    private enum class Step { HOME, LINK, DEVICE }

    private lateinit var kit: Kit
    private lateinit var root: FrameLayout
    private var step = Step.HOME
    private var link = ""
    private var work: Job? = null
    private var askedForAccess = false
    private var shownAccess: PhotoAccess? = null

    private val askAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askedForAccess = true
        if (step == Step.DEVICE) showDevice()
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) useFolder(uri)
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        kit = Kit(this, app.ambience ?: Ambience.default)
        root = FrameLayout(this).apply { setBackgroundColor(kit.color(R.color.background)) }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        link = savedInstanceState?.getString("link").orEmpty()
        step = savedInstanceState?.getString("step")?.let { Step.valueOf(it) } ?: Step.HOME
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { delay(5_000); playHero() } }
        }
        if (savedInstanceState == null && intent.action == Intent.ACTION_SEND) useShared(intent) else show(step)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (kit.wide == (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)) return
        kit = Kit(this, kit.ambience)
        hero = null; samples = null
        // While an album is being read its screen stays; it leaves by itself.
        if (work?.isActive != true) show(step)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_SEND) useShared(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("step", step.name)
        outState.putString("link", link)
    }

    override fun onResume() {
        super.onResume()
        // Back from the system settings, where the access may have been changed.
        if (step == Step.DEVICE && shownAccess != null && LocalAlbums.access(this) != shownAccess) showDevice()
    }

    private fun goBack() {
        work?.cancel()
        when {
            step != Step.HOME -> show(Step.HOME)
            // Without a source there is nothing behind this screen.
            app.prefs.source == null -> finishAffinity()
            else -> finish()
        }
    }

    private fun show(next: Step) {
        step = next
        when (next) { Step.HOME -> showHome(); Step.LINK -> showLink(); Step.DEVICE -> showDevice() }
    }

    // ---- The picture at the side ----

    private var hero: MiniScreen? = null
    private var samples: Samples? = null
    private var round = 0

    /** A frame with painted scenes, or with the user's own photos once there are some. */
    private fun pane(): View {
        val screen = hero ?: MiniScreen(this, kit.dp(4).toFloat()).also { new ->
            hero = new
            new.look(Look(clock = true, date = true))
            new.slides.motion = true
            new.slides.slideMs = 6_000
            lifecycleScope.launch {
                samples = if (app.prefs.source == null) Samples.scenes(kit.wide) else Samples.load(this@SetupActivity, app.ambience?.photoId)
                playHero()
            }
        }
        ((screen.parent as? ViewGroup))?.removeView(screen)
        val frame = kit.framed(screen)
        return if (kit.wide) frame else FrameLayout(this).apply {
            clipChildren = false; clipToPadding = false
            addView(frame, FrameLayout.LayoutParams(kit.uprightFrame(270), -2, Gravity.CENTER_HORIZONTAL))
        }
    }

    private fun playHero() {
        val s = samples ?: return
        hero?.show(s.full(round++), Transition.FADE, 2_000)
    }

    private fun setPage(content: View, centered: Boolean = false, maxWidth: Int = 560, picture: Boolean = true) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        root.removeAllViews()
        root.addView(kit.page(if (picture) pane() else null, content, maxWidth, centered), FrameLayout.LayoutParams(-1, -1))
        root.requestApplyInsets()
    }

    private fun header(title: String) = kit.row(
        kit.iconButton(R.drawable.ic_back, getString(R.string.back)) { goBack() },
        kit.heading(title, 30f).apply { setPadding(kit.dp(16), 0, 0, 0) },
    ) { setPadding(0, 0, 0, kit.dp(22)) }

    // ---- First choice ----

    private fun showHome() {
        val first = app.prefs.source == null
        val content = kit.column {
            if (first) {
                addView(kit.heading(getString(R.string.welcome_title), 44f))
                addView(kit.text(getString(R.string.welcome_text), 17f, R.color.muted).apply { setPadding(0, kit.dp(14), 0, kit.dp(30)) })
            } else addView(header(getString(R.string.change_title)))
            addView(option(R.drawable.ic_cloud, R.string.google_title, R.string.google_text) { show(Step.LINK) })
            addView(option(R.drawable.ic_device, R.string.device_title, R.string.device_text) { show(Step.DEVICE) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(14) })
        }
        setPage(content, centered = kit.wide)
    }

    private fun option(icon: Int, title: Int, detail: Int, onClick: () -> Unit) = kit.row(
        FrameLayout(this).apply {
            background = kit.shape(kit.ambience.accent and 0x00FFFFFF or 0x2E000000, 16)
            addView(kit.icon(icon), FrameLayout.LayoutParams(kit.dp(28), kit.dp(28), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(kit.dp(56), kit.dp(56))
        },
    ) {
        addView(
            kit.column(kit.heading(getString(title), 22f), kit.detail(getString(detail)).apply { textSize = 15f; setPadding(0, kit.dp(4), 0, 0) }),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(18) },
        )
        background = kit.pressable(kit.color(R.color.card), 18)
        setPadding(kit.dp(20), kit.dp(22), kit.dp(20), kit.dp(22))
        isFocusable = true
        setOnClickListener { onClick() }
    }

    // ---- Google Photos ----

    private fun showLink(error: String? = null) {
        val field = EditText(this).apply {
            setText(link); hint = getString(R.string.link_hint)
            setTextColor(kit.color(R.color.text)); setHintTextColor(kit.color(R.color.muted)); textSize = 17f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            isSingleLine = true
            textDirection = View.TEXT_DIRECTION_LTR
            contentDescription = getString(R.string.link_title)
            background = kit.shape(kit.color(R.color.field), 14)
            setPadding(kit.dp(18), kit.dp(14), kit.dp(18), kit.dp(14))
            // The link is a key to the album; keep it out of the keyboard's memory.
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val problem = kit.text(error.orEmpty(), 15f, R.color.danger).apply { visibility = if (error == null) View.GONE else View.VISIBLE; setPadding(kit.dp(4), kit.dp(12), 0, 0) }
        fun fail(message: Int) { problem.text = getString(message); problem.visibility = View.VISIBLE }
        fun go() {
            link = field.text.toString().trim()
            when {
                AlbumLink.extract(link) != null -> connect(Source(SourceType.GOOGLE, link, ""))
                AlbumLink.isPrivateLink(link) -> fail(R.string.private_link)
                else -> fail(R.string.bad_link)
            }
        }
        field.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_NULL) go(); true }
        val paste = kit.button(getString(R.string.paste), primary = false) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val found = AlbumLink.extract(clip)
            when {
                found != null -> { field.setText(found); field.setSelection(found.length); go() }
                AlbumLink.isPrivateLink(clip) -> fail(R.string.private_link)
                else -> fail(R.string.clipboard_empty)
            }
        }
        val content = kit.column(
            header(getString(R.string.google_title)),
            kit.column(
                stepLine(1, R.string.link_step1), stepLine(2, R.string.link_step2), stepLine(3, R.string.link_step3),
            ),
            kit.row {
                setPadding(0, kit.dp(20), 0, 0)
                addView(field, LinearLayout.LayoutParams(0, -2, 1f))
                addView(paste, LinearLayout.LayoutParams(-2, -2).apply { marginStart = kit.dp(10) })
            },
            problem,
            kit.button(getString(R.string.start_slideshow)) { go() }.apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(18) }
            },
            kit.detail(getString(R.string.link_privacy)).apply { setPadding(kit.dp(4), kit.dp(16), kit.dp(4), 0) },
        )
        setPage(content, centered = kit.wide)
    }

    private fun stepLine(number: Int, text: Int) = kit.row(
        kit.text(number.toString(), 14f, R.color.accent, bold = true).apply {
            gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER
            background = kit.shape(kit.ambience.accent and 0x00FFFFFF or 0x2E000000, 9)
            layoutParams = LinearLayout.LayoutParams(kit.dp(28), kit.dp(28))
        },
    ) {
        addView(kit.text(getString(text), 16f), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(14) })
        setPadding(0, kit.dp(7), 0, kit.dp(7))
    }

    private fun useShared(intent: Intent) {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        link = AlbumLink.extract(text) ?: text
        step = Step.LINK
        if (AlbumLink.extract(text) != null) connect(Source(SourceType.GOOGLE, link, ""))
        else showLink(getString(if (AlbumLink.isPrivateLink(text)) R.string.private_link else R.string.bad_link))
    }

    // ---- This device ----

    private fun showDevice() {
        val access = LocalAlbums.access(this)
        shownAccess = access
        val content = kit.column(header(getString(R.string.choose_album)))
        if (access == PhotoAccess.NONE) {
            content.addView(kit.card(
                kit.heading(getString(R.string.permission_title), 22f),
                kit.detail(getString(R.string.permission_text)).apply { textSize = 15f; setPadding(0, kit.dp(6), 0, kit.dp(18)) },
                kit.button(getString(if (canAsk()) R.string.permission_allow else R.string.permission_settings)) { requestAccess() }
                    .apply { layoutParams = LinearLayout.LayoutParams(-2, -2) },
            ).apply { setPadding(kit.dp(22), kit.dp(22), kit.dp(22), kit.dp(22)) })
            content.addView(folderButton())
            setPage(content, centered = kit.wide)
            return
        }
        if (access == PhotoAccess.PARTIAL) content.addView(kit.card(
            kit.detail(getString(R.string.partial_text)).apply { textSize = 15f },
            kit.button(getString(R.string.partial_action), primary = false) { requestAccess() }
                .apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = kit.dp(12) } },
        ).apply { setPadding(kit.dp(20), kit.dp(16), kit.dp(20), kit.dp(16)); layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = kit.dp(18) } })
        val grid = Grid(this, kit.dp(220), kit.dp(20))
        content.addView(grid)
        content.addView(folderButton())
        setPage(content, maxWidth = 1160, picture = false)
        work?.cancel()
        work = lifecycleScope.launch {
            val albums = withContext(Dispatchers.IO) { runCatching { LocalAlbums.albums(this@SetupActivity) }.getOrDefault(emptyList()) }
            if (albums.isEmpty()) content.addView(kit.detail(getString(R.string.no_albums)).apply { textSize = 16f; setPadding(0, 0, 0, kit.dp(16)) }, content.indexOfChild(grid))
            for (album in albums) {
                val (cell, image) = albumCell(album)
                grid.addView(cell)
                launch { withContext(Dispatchers.IO) { runCatching { contentResolver.loadThumbnail(album.cover, Size(480, 480), null) }.getOrNull() }?.let(image::setImageBitmap) }
            }
        }
    }

    private fun canAsk() = !askedForAccess || LocalAlbums.permissions.any { shouldShowRequestPermissionRationale(it) }

    private fun requestAccess() {
        if (canAsk()) askAccess.launch(LocalAlbums.permissions)
        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun folderButton() = kit.button(getString(R.string.choose_folder), primary = false) {
        try { pickFolder.launch(null) } catch (_: android.content.ActivityNotFoundException) { toast(getString(R.string.not_available)) }
    }.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = kit.dp(20) } }

    private fun albumCell(album: DeviceAlbum): Pair<View, ImageView> {
        val name = if (album.id == LocalAlbums.ALL) getString(R.string.all_photos) else album.name
        val image = CoverImage(this)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.background = kit.shape(kit.color(R.color.field), 12)
        image.foreground = kit.pressable(Color.TRANSPARENT, 12)
        image.clipToOutline = true
        val cell = kit.column(
            image,
            kit.heading(name, 20f).apply { isAccessibilityHeading = false; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(kit.dp(2), kit.dp(12), kit.dp(2), kit.dp(2)) },
            kit.detail(getString(R.string.photos_count, album.count)).apply { setPadding(kit.dp(2), 0, 0, kit.dp(6)) },
        ).apply {
            isFocusable = true
            setOnClickListener { connect(Source(SourceType.DEVICE_ALBUM, album.id, if (album.id == LocalAlbums.ALL) "" else album.name)) }
        }
        return cell to image
    }

    private fun useFolder(uri: Uri) {
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':').ifEmpty { getString(R.string.folder) }
        connect(Source(SourceType.FOLDER, uri.toString(), name))
    }

    // ---- Connecting ----

    private fun connect(source: Source) {
        val progress = kit.heading(getString(R.string.reading_album), 26f).apply { setPadding(0, kit.dp(22), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        setPage(kit.column(
            ProgressBar(this).apply { indeterminateTintList = ColorStateList.valueOf(kit.color(R.color.accent)); layoutParams = LinearLayout.LayoutParams(kit.dp(48), kit.dp(48)) },
            progress,
        ), centered = true)
        work?.cancel()
        work = lifecycleScope.launch {
            val counter = launch {
                app.sync.state.collect { if (it is SyncState.Listing && it.found > 0) progress.text = getString(R.string.found_photos, it.found) }
            }
            try {
                app.sync.connect(source)
                startActivity(Intent(this@SetupActivity, SlideshowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = connectError(e)
                if (step == Step.LINK) showLink(text) else { show(step); toast(text) }
            } finally {
                counter.cancel()
            }
        }
    }

    private fun connectError(e: Exception) = getString(
        when (app.sync.describe(e)) {
            SyncError.OFFLINE -> R.string.connect_offline
            SyncError.UNAVAILABLE -> R.string.connect_unavailable
            SyncError.FORMAT -> R.string.connect_format
            SyncError.EMPTY -> R.string.waiting_nothing
            SyncError.PERMISSION -> R.string.err_permission
            else -> R.string.connect_failed
        },
    )

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
