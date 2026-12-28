package io.github.yayaya142.photoframe.show

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.sync.SyncWorker
import io.github.yayaya142.photoframe.system.Kiosk
import io.github.yayaya142.photoframe.system.NudgeActivity
import io.github.yayaya142.photoframe.ui.Lang
import io.github.yayaya142.photoframe.ui.SettingsActivity
import io.github.yayaya142.photoframe.ui.SetupActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The front door: with a source it shows photos right away, without one it asks for it. */
class SlideshowActivity : ComponentActivity() {
    internal var controller: SlideshowController? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // A frame started by Tasker should show photos even if the tablet was dark and locked.
        // The settings stay behind the lock.
        setShowWhenLocked(true)
        setTurnScreenOn(!Kiosk.isInCharge(this))
        val root = FrameLayout(this)
        setContentView(root)
        controller = SlideshowController(
            this, root, lifecycleScope,
            onTap = { false },
            onSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            setBrightness = { value -> window.attributes = window.attributes.apply { screenBrightness = value } },
        )
        // Not needed for the first photo, so it does not get to delay it.
        lifecycleScope.launch(Dispatchers.IO) { delay(4_000); SyncWorker.schedule(applicationContext) }
    }

    override fun onStart() {
        super.onStart()
        if (app.prefs.source == null) {
            startActivity(Intent(this, SetupActivity::class.java))
            return
        }
        controller?.start()
    }

    /** A short visit to another screen may end before this one was stopped, with another album chosen. */
    override fun onResume() {
        super.onResume()
        nudging = false
        // The kiosk decides when the screen is on, and only opens photos while it is.
        val kiosk = Kiosk.isInCharge(this)
        setTurnScreenOn(!kiosk)
        if (app.prefs.source == null) return
        controller?.start()
        if (kiosk) { leaveLockScreen(); watchKiosk() }
    }

    /**
     * The slideshow shows above the lock screen, but while that is there the kiosk reports no app at
     * all and opens none. Without a code it protects nothing, so it can go. With one, Android would
     * ask for it over the photos, so it is left alone.
     */
    private fun leaveLockScreen() {
        val lock = getSystemService(KeyguardManager::class.java)
        if (unlocks >= MOST_UNLOCKS || !lock.isKeyguardLocked || lock.isDeviceSecure || !getSystemService(PowerManager::class.java).isInteractive) return
        unlocks++
        lock.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { Log.i("PhotoFrame", "Lock screen without a code closed for the kiosk") }
            override fun onDismissError() { Log.i("PhotoFrame", "Lock screen could not be closed yet") }
        })
    }

    private var unlocks = 0
    private var watch: Job? = null
    private var nudges = 0
    private var nudging = false

    /** Makes sure that the kiosk knows about the photos, mostly in the first moments after something else was open. */
    private fun watchKiosk() {
        if (watch?.isActive == true) return
        watch = lifecycleScope.launch {
            var looks = 0
            while (true) {
                delay(if (looks++ < 15) 2_000 else 60_000)
                if (lifecycle.currentState == Lifecycle.State.RESUMED) leaveLockScreen()
                if (lifecycle.currentState != Lifecycle.State.RESUMED || withContext(Dispatchers.IO) { Kiosk.seesPhotos(applicationContext) }) continue
                // Not over the lock screen, which would show itself for a moment. And if it does not help, not forever.
                if (nudges >= MOST_NUDGES || lifecycle.currentState != Lifecycle.State.RESUMED || getSystemService(KeyguardManager::class.java).isKeyguardLocked) continue
                nudges++
                Log.i("PhotoFrame", "The kiosk does not see the photos, reminder $nudges")
                nudging = true
                setTranslucent(true)
                NudgeActivity.open(this@SlideshowActivity)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (nudges > 0 && !nudging) setTranslucent(false)
    }

    override fun onStop() {
        if (!nudging) NudgeActivity.close()
        watch?.cancel()
        nudges = 0
        unlocks = 0
        controller?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        controller?.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.insetsController?.run {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val c = controller ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_SPACE -> c.next()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> c.previous()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU -> c.tap()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private companion object { const val MOST_NUDGES = 4; const val MOST_UNLOCKS = 5 }
}
