package io.github.yayaya142.photoframe.ui

import android.Manifest
import android.content.ClipboardManager
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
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
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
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
import io.github.yayaya142.photoframe.google.AccountException
import io.github.yayaya142.photoframe.google.AlbumLink
import io.github.yayaya142.photoframe.local.DeviceAlbum
import io.github.yayaya142.photoframe.local.LocalAlbums
import io.github.yayaya142.photoframe.local.PhotoAccess
import io.github.yayaya142.photoframe.local.PickedPhotos
import io.github.yayaya142.photoframe.network.NetworkAddress
import io.github.yayaya142.photoframe.network.NetworkLogin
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
    private enum class Step { HOME, PICK, ACCOUNT, LINK, NETWORK, DEVICE }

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

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { usePicked(it) }
    private val pickInApp = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@registerForActivityResult
        val clip = data.clipData
        usePicked(if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data.data))
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.leftSlideshow = true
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
        when {
            savedInstanceState != null -> show(step)
            intent.isShare() -> useShared(intent)
            intent.getBooleanExtra(ADD, false) -> { show(Step.PICK); openPicker() }
            intent.getBooleanExtra(ACCOUNT, false) -> show(Step.ACCOUNT)
            else -> show(step)
        }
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
        if (intent.isShare()) useShared(intent)
    }

    private fun Intent.isShare() = action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE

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
            step == Step.ACCOUNT && intent.getBooleanExtra(ACCOUNT, false) -> finish()
            step == Step.ACCOUNT -> show(Step.PICK)
            step != Step.HOME -> show(Step.HOME)
            // Without a source there is nothing behind this screen.
            app.prefs.source == null -> finishAffinity()
            else -> finish()
        }
    }

    private fun show(next: Step) {
        step = next
        when (next) { Step.HOME -> showHome(); Step.PICK -> showPick(); Step.ACCOUNT -> showAccount(); Step.LINK -> showLink(); Step.NETWORK -> showNetwork(); Step.DEVICE -> showDevice() }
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
                addView(kit.heading(getString(R.string.welcome_title), 38f))
                addView(kit.text(getString(R.string.welcome_text), 17f, R.color.muted).apply { setPadding(0, kit.dp(8), 0, kit.dp(20)) })
            } else addView(header(getString(R.string.change_title)))
            addView(option(R.drawable.ic_cloud, R.string.picked_title, R.string.picked_text) { show(Step.PICK) })
            addView(option(R.drawable.ic_link, R.string.google_title, R.string.google_text) { show(Step.LINK) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) })
            addView(option(R.drawable.ic_network, R.string.net_title, R.string.net_text) { show(Step.NETWORK) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) })
            addView(option(R.drawable.ic_device, R.string.device_title, R.string.device_text) { show(Step.DEVICE) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) })
        }
        setPage(content, centered = kit.wide)
    }

    private fun option(icon: Int, title: Int, detail: Int, onClick: () -> Unit) = kit.row(
        FrameLayout(this).apply {
            background = kit.shape(kit.ambience.accent and 0x00FFFFFF or 0x2E000000, 16)
            addView(kit.icon(icon), FrameLayout.LayoutParams(kit.dp(28), kit.dp(28), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(kit.dp(52), kit.dp(52))
        },
    ) {
        addView(
            kit.column(kit.heading(getString(title), 22f), kit.detail(getString(detail)).apply { textSize = 15f; setPadding(0, kit.dp(4), 0, 0) }),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(18) },
        )
        background = kit.pressable(kit.color(R.color.card), 18)
        setPadding(kit.dp(18), kit.dp(12), kit.dp(18), kit.dp(12))
        isFocusable = true
        setOnClickListener { onClick() }
    }

    // ---- Photos picked by hand ----

    /** Google lets no app read existing albums; a picker of Android or of Google Photos may. */
    private fun showPick() {
        val inApp = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).setPackage("com.google.android.apps.photos")
        setPage(kit.column(
            header(getString(R.string.picked_title)),
            kit.column(stepLine(1, R.string.picked_step1), stepLine(2, if (Build.VERSION.SDK_INT < 31) R.string.picked_step2_old else R.string.picked_step2), stepLine(3, R.string.picked_step3)),
            kit.button(getString(R.string.picked_choose)) { openPicker() }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(20) } },
        ) {
            if (inApp.resolveActivity(packageManager) != null) addView(
                kit.button(getString(R.string.picked_app), primary = false) { launchOrSay { pickInApp.launch(inApp) } },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) },
            )
            val before = if (app.prefs.sourceType == SourceType.PICKED) app.repo.stats().let { it.total + it.hidden } else 0
            if (before > 0) addView(
                kit.button(resources.getQuantityString(R.plurals.picked_clear, before, before), primary = false) { askToClear() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) },
            )
            addView(
                kit.button(getString(R.string.account_offer), primary = false) { show(Step.ACCOUNT) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) },
            )
            addView(kit.detail(getString(R.string.picked_privacy)).apply { setPadding(kit.dp(4), kit.dp(16), kit.dp(4), 0) })
        }, centered = kit.wide)
    }

    private fun askToClear() {
        AlertDialog.Builder(this)
            .setMessage(R.string.picked_clear_ask)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.picked_clear_yes) { _, _ -> lifecycleScope.launch { app.sync.clearPicked(); samples = null; hero = null; show(Step.PICK) } }
            .show()
    }

    private fun openPicker() = launchOrSay {
        pickPhotos.launch(PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
            .setDefaultTab(ActivityResultContracts.PickVisualMedia.DefaultTab.AlbumsTab)
            .build())
    }

    private fun launchOrSay(launch: () -> Unit) = try { launch() } catch (_: android.content.ActivityNotFoundException) { toast(getString(R.string.not_available)) }

    private fun usePicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        step = Step.PICK
        // The copying goes on in the background when this screen is left.
        val chosen = uris.distinct()
        val copying = app.sync.addPicked(chosen)
        // A few photos are enough to begin; the others join while the slideshow runs. That needs
        // access that outlives this screen: Android's picker gives it, sharing does not.
        val early = PickedPhotos.held(this, chosen)
        val progress = showProgress(getString(R.string.syncing_download, 0, uris.size))
        work?.cancel()
        work = lifecycleScope.launch {
            val counter = launch {
                app.sync.state.collect { if (it is SyncState.Downloading) progress.text = getString(R.string.syncing_download, it.done, it.total) }
            }
            try {
                while (early && !copying.isCompleted && ((app.sync.state.value as? SyncState.Downloading)?.done ?: 0) < ENOUGH) delay(100)
                if (early && !copying.isCompleted && app.prefs.sourceType == SourceType.PICKED && app.repo.stats().ready > 0) {
                    // This screen is about to close, so the rest is reported by the app itself.
                    val app = app
                    app.scope.launch(Dispatchers.Main) { runCatching { copying.await() }.onSuccess { app.reportPicked(it, chosen.size) } }
                } else app.reportPicked(copying.await(), chosen.size)
                openSlideshow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(Step.PICK)
                toast(if (app.sync.describe(e) == SyncError.STORAGE) getString(R.string.err_storage) else getString(R.string.picked_failed))
            } finally {
                counter.cancel()
            }
        }
    }

    // ---- Albums of the user's own account, kept up to date ----

    private val pickClientFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Such a file is under a kilobyte; anything large is something else.
            val text = runCatching { contentResolver.openInputStream(uri)!!.bufferedReader().use { r -> CharArray(20_000).let { String(it, 0, maxOf(0, r.read(it))) } } }.getOrDefault("")
            if (!runCatching { app.account.useClientFile(text) }.getOrDefault(false)) toast(getString(R.string.account_bad_file))
            show(Step.ACCOUNT)
        }
    }

    private fun showAccount() {
        val store = app.accountStore
        val below = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) }
        setPage(kit.column(header(getString(R.string.account_title))) {
            addView(kit.text(getString(R.string.account_text), 16f, R.color.muted).apply { setPadding(0, 0, 0, kit.dp(14)) })
            when {
                !store.hasClient -> {
                    addView(kit.column(stepLine(1, R.string.account_step1), stepLine(2, R.string.account_step2), stepLine(3, R.string.account_step3)).apply { setPadding(0, 0, 0, kit.dp(14)) })
                    addView(kit.button(getString(R.string.account_file)) { launchOrSay { pickClientFile.launch(arrayOf("*/*")) } })
                    addView(kit.button(getString(R.string.account_guide), primary = false) { openInBrowser(GUIDE) }, below)
                }
                !store.signedIn -> {
                    addView(kit.button(getString(R.string.account_sign_in)) { signIn() })
                    addView(kit.button(getString(R.string.account_other_file), primary = false) { launchOrSay { pickClientFile.launch(arrayOf("*/*")) } }, below)
                }
                else -> {
                    addView(kit.button(getString(R.string.account_albums)) { chooseAlbums() })
                    addView(kit.button(getString(R.string.account_sign_out), primary = false) { askToDisconnect() }, below)
                }
            }
        }, centered = kit.wide)
    }

    private fun askToDisconnect() {
        AlertDialog.Builder(this)
            .setMessage(R.string.account_sign_out_ask)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.account_sign_out) { _, _ ->
                showProgress(getString(R.string.account_connecting))
                accountWork { withContext(Dispatchers.IO) { app.account.disconnect() }; show(Step.ACCOUNT) }
            }
            .show()
    }

    /** Runs a step of the sign-in; whatever goes wrong is explained and leads back to the start of it. */
    private fun accountWork(block: suspend () -> Unit) {
        work?.cancel()
        work = lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(Step.ACCOUNT)
                toast(getString(when ((e as? AccountException)?.reason) {
                    AccountException.Reason.NOT_APPROVED -> R.string.err_not_approved
                    AccountException.Reason.SIGN_IN_AGAIN -> R.string.err_sign_in
                    AccountException.Reason.DENIED -> R.string.account_denied
                    AccountException.Reason.TIMED_OUT -> R.string.account_timed_out
                    AccountException.Reason.WRONG_CLIENT -> R.string.account_wrong_client
                    AccountException.Reason.NO_ALBUMS -> R.string.err_no_albums
                    null -> R.string.connect_offline
                }))
            }
        }
    }

    private fun signIn() {
        showProgress(getString(R.string.account_connecting))
        accountWork {
            val code = withContext(Dispatchers.IO) { app.account.startSignIn(getString(R.string.app_name)) }
            showOnPhone(R.string.account_scan, code.address, code.code)
            withContext(Dispatchers.IO) { app.account.awaitSignIn(code) }
            letChoose()
        }
    }

    private fun chooseAlbums() {
        showProgress(getString(R.string.account_connecting))
        accountWork { letChoose() }
    }

    private suspend fun letChoose() {
        val name = getString(R.string.app_name)
        val device = withContext(Dispatchers.IO) { app.account.device(name) }
        if (device.ready) { // Chosen before: the user says when the changes are done.
            showOnPhone(R.string.account_choose, device.settingsUri, null) { connect(Source(SourceType.ACCOUNT, device.id, "")) }
            return
        }
        showOnPhone(R.string.account_choose, device.settingsUri, null)
        withContext(Dispatchers.IO) { app.account.awaitAlbums(name) }
        connect(Source(SourceType.ACCOUNT, device.id, ""))
    }

    /** An address to open on the phone, where the user is signed in to Google, or right here. */
    private fun showOnPhone(title: Int, address: String, code: String?, onDone: (() -> Unit)? = null) {
        val text = kit.column(kit.heading(getString(title), 28f)) {
            if (code != null) {
                addView(kit.text(getString(R.string.account_code, address.removePrefix("https://")), 16f, R.color.muted).apply { setPadding(0, kit.dp(10), 0, 0) })
                addView(kit.heading(code, 40f).apply { setPadding(0, kit.dp(10), 0, 0); letterSpacing = .08f; setTextIsSelectable(true) })
            } else addView(kit.text(getString(R.string.account_choose_text), 16f, R.color.muted).apply { setPadding(0, kit.dp(10), 0, 0) })
            if (onDone != null) addView(kit.button(getString(R.string.start_slideshow)) { onDone() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(20) })
            addView(kit.button(getString(R.string.account_here), primary = false) { openInBrowser(address) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(if (onDone != null) 10 else 20) })
            if (onDone == null) addView(kit.detail(getString(R.string.account_waiting)).apply { setPadding(kit.dp(2), kit.dp(14), 0, 0) })
        }
        val picture = ImageView(this).apply {
            setImageBitmap(QrCode.of(address, kit.dp(240)))
            contentDescription = getString(R.string.account_qr)
            background = kit.shape(Color.WHITE, 18)
            setPadding(kit.dp(14), kit.dp(14), kit.dp(14), kit.dp(14))
        }
        val size = LinearLayout.LayoutParams(kit.dp(268), kit.dp(268))
        setPage(kit.column(header(getString(R.string.account_title))) {
            if (kit.wide) addView(kit.row(picture) { addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = kit.dp(36) }) }.also { picture.layoutParams = size })
            else { addView(picture, size); addView(text, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(26) }) }
        }, centered = kit.wide, maxWidth = 760, picture = false)
    }

    private fun openInBrowser(address: String) = launchOrSay { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }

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
        val photos = if (intent.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        // Only what another app hands over; an address of a file could point into this app itself.
        photos.filter { it.scheme == "content" }.let { if (it.isNotEmpty()) { usePicked(it); return } }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        link = AlbumLink.extract(text) ?: text
        step = Step.LINK
        if (AlbumLink.extract(text) != null) connect(Source(SourceType.GOOGLE, link, ""))
        else showLink(getString(if (AlbumLink.isPrivateLink(text)) R.string.private_link else R.string.bad_link))
    }

    // ---- A folder on the home network ----

    private var typed: NetworkLogin? = null
    private val askNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val login = typed ?: return@registerForActivityResult
        if (allowed) connectNetwork(login) else showNetwork(getString(R.string.net_permission))
    }

    private fun input(hint: Int, value: String, type: Int, last: Boolean = false) = EditText(this).apply {
        isSingleLine = true // Before the type: it would uncover a password.
        inputType = type
        typeface = Typeface.DEFAULT // Password fields would use another one.
        setText(value); this.hint = getString(hint); contentDescription = getString(hint)
        setTextColor(kit.color(R.color.text)); setHintTextColor(kit.color(R.color.muted)); textSize = 17f
        textDirection = View.TEXT_DIRECTION_LTR
        background = kit.shape(kit.color(R.color.field), 14)
        setPadding(kit.dp(18), kit.dp(14), kit.dp(18), kit.dp(14))
        imeOptions = (if (last) EditorInfo.IME_ACTION_GO else EditorInfo.IME_ACTION_NEXT) or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(10) }
    }

    private fun showNetwork(error: String? = null) {
        val saved = app.networkStore.login
        val before = typed ?: saved
        val text = InputType.TYPE_CLASS_TEXT
        val address = input(R.string.net_address, before?.address.orEmpty(), text or InputType.TYPE_TEXT_VARIATION_URI)
        val user = input(R.string.net_user, before?.user.orEmpty(), text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        // A saved password is never shown again; an empty field keeps it.
        val password = input(if (saved == null) R.string.net_password else R.string.net_password_saved, "", text or InputType.TYPE_TEXT_VARIATION_PASSWORD, last = true)
        val problem = kit.text(error.orEmpty(), 15f, R.color.danger).apply { visibility = if (error == null) View.GONE else View.VISIBLE; setPadding(kit.dp(4), kit.dp(12), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun go() {
            val where = NetworkAddress.parse(address.text.toString())
            val name = user.text.toString().trim()
            // The saved password goes only to the server and user it belongs to.
            val same = saved != null && where != null && NetworkAddress.parse(saved.address)?.host.equals(where.host, true) && saved.user == name
            val key = password.text.toString().ifEmpty { if (same) saved.password else "" }
            typed = NetworkLogin(where?.toString() ?: address.text.toString().trim(), name, "")
            if (where == null || name.isEmpty() || key.isEmpty()) {
                problem.text = getString(if (where == null) R.string.net_bad_address else R.string.net_no_password); problem.visibility = View.VISIBLE
                return
            }
            val login = NetworkLogin(where.toString(), name, key).also { typed = it }
            if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) askNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            else connectNetwork(login)
        }
        password.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_NULL) go(); true }
        setPage(kit.column(
            header(getString(R.string.net_title)),
            kit.text(getString(R.string.net_help), 16f, R.color.muted).apply { setPadding(0, 0, 0, kit.dp(8)) },
            address, user, password, problem,
            kit.button(getString(R.string.start_slideshow)) { go() }.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(18) } },
            kit.detail(getString(R.string.net_privacy)).apply { setPadding(kit.dp(4), kit.dp(16), kit.dp(4), 0) },
        ), centered = kit.wide)
    }

    private fun connectNetwork(login: NetworkLogin) = connect(Source(SourceType.NETWORK, login.address, NetworkAddress.parse(login.address)!!.name), login)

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
            kit.detail(resources.getQuantityString(R.plurals.photos_count, album.count, album.count)).apply { setPadding(kit.dp(2), 0, 0, kit.dp(6)) },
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

    private fun showProgress(text: String): TextView {
        val progress = kit.heading(text, 26f).apply { setPadding(0, kit.dp(22), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        setPage(kit.column(
            ProgressBar(this).apply { indeterminateTintList = ColorStateList.valueOf(kit.color(R.color.accent)); layoutParams = LinearLayout.LayoutParams(kit.dp(48), kit.dp(48)) },
            progress,
        ), centered = true)
        return progress
    }

    private fun openSlideshow() {
        startActivity(Intent(this, SlideshowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    private fun connect(source: Source, login: NetworkLogin? = null) {
        val progress = showProgress(getString(R.string.reading_album))
        work?.cancel()
        work = lifecycleScope.launch {
            val counter = launch {
                app.sync.state.collect { if (it is SyncState.Listing && it.found > 0) progress.text = getString(R.string.found_photos, it.found) }
            }
            try {
                app.sync.connect(source, login)
                openSlideshow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = connectError(e)
                if (step == Step.LINK) showLink(text) else if (step == Step.NETWORK) showNetwork(text) else { show(step); toast(text) }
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
            SyncError.NET_UNREACHABLE -> R.string.net_unreachable
            SyncError.NET_DENIED -> R.string.net_denied
            SyncError.NET_MISSING -> R.string.net_missing
            SyncError.SIGN_IN -> R.string.err_sign_in
            SyncError.NOT_APPROVED -> R.string.err_not_approved
            SyncError.NO_ALBUMS -> R.string.err_no_albums
            else -> R.string.connect_failed
        },
    )

    private fun Context.reportPicked(saved: Int, chosen: Int) {
        if (saved < chosen) Toast.makeText(this, getString(R.string.picked_some, saved, chosen), Toast.LENGTH_LONG).show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    companion object {
        /** Asks right away for more photos. */
        const val ADD = "add"
        /** Opens the page of the connected Google account. */
        const val ACCOUNT = "account"
        /** With this many copied photos the slideshow can begin. */
        private const val ENOUGH = 3
        private const val GUIDE = "https://github.com/yayaya142/photo-frame-app/blob/main/docs/google-account.md"
    }
}
