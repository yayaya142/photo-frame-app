package io.github.yayaya142.photoframe.system

import android.app.Activity
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.show.SlideshowActivity
import java.lang.ref.WeakReference

/**
 * Office Panel Kiosk (com.officepanel.kiosk) opens a photo app like a launcher does, turns the
 * screen on and off, and sets the brightness of the tablet. Beside it, this app does none of that.
 */
object Kiosk {
    const val PACKAGE = "com.officepanel.kiosk"

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getApplicationInfo(PACKAGE, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun isInCharge(context: Context) = context.app.prefs.kiosk && isInstalled(context)

    /**
     * Whether the kiosk can tell that this app is on the screen. It reads Android's list of opened
     * and closed screens and goes by the last entry. This reads the app's own part of that list,
     * for which no permission is needed, in the same way.
     */
    fun seesPhotos(context: Context): Boolean = try {
        val now = System.currentTimeMillis()
        val events = context.getSystemService(UsageStatsManager::class.java).queryEventsForSelf(now - 86_400_000, now)
        val event = UsageEvents.Event()
        var open: Boolean? = null
        while (events.getNextEvent(event)) when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> open = true
            UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> open = false
        }
        open ?: true
    } catch (_: Exception) {
        true // Nothing to go by, for example while the tablet was never unlocked.
    }
}

/**
 * Never seen. The kiosk goes by the last entry in Android's list of opened and closed screens. When
 * another screen of this app closes, its "closed" is listed after the slideshow's "opened" and hides
 * that the slideshow is back. This opens for a moment and hands back to the slideshow, which then is
 * the last one that opened. It must not close by itself, or its own "closed" would come last again:
 * it waits behind the slideshow, which is made see-through for this, until that leaves the screen.
 */
class NudgeActivity : Activity() {
    private var handBack = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        waiting = WeakReference(this)
        // Brought back by Android rather than by the slideshow.
        if (savedInstanceState != null) handBack = false
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handBack = true
    }

    override fun onResume() {
        super.onResume()
        // Without the slideshow in front there is nothing to wait for.
        if (!handBack) return finishAndRemoveTask()
        handBack = false
        setTranslucent(true)
        startActivity(Intent(this, SlideshowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    /** While it waits it covers what is behind, so that the kiosk's dashboard does not go on running there. */
    override fun onPause() {
        super.onPause()
        if (!isFinishing) setTranslucent(false)
    }

    companion object {
        private var waiting: WeakReference<NudgeActivity>? = null

        fun open(from: Activity) = from.startActivity(Intent(from, NudgeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))

        fun close() { waiting?.get()?.finishAndRemoveTask(); waiting = null }
    }
}
