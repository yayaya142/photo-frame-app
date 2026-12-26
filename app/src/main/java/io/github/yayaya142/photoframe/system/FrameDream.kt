package io.github.yayaya142.photoframe.system

import android.content.Context
import android.service.dreams.DreamService
import android.widget.FrameLayout
import io.github.yayaya142.photoframe.show.SlideshowController
import io.github.yayaya142.photoframe.ui.Lang
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** The same slideshow as an Android screen saver: swipes change photos, a tap closes it. */
class FrameDream : DreamService() {
    private var scope: CoroutineScope? = null
    private var controller: SlideshowController? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        val root = FrameLayout(this)
        setContentView(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { this.scope = it }
        controller = SlideshowController(
            this, root, scope,
            onTap = { finish(); true },
            onSettings = {},
            setBrightness = { value -> window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = value } } },
        )
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); controller?.start() }
    override fun onDreamingStopped() { controller?.stop(); super.onDreamingStopped() }

    override fun onDetachedFromWindow() {
        controller?.release()
        scope?.cancel()
        super.onDetachedFromWindow()
    }
}
