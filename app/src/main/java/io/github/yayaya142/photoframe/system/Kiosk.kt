package io.github.yayaya142.photoframe.system

import android.app.Activity
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import io.github.yayaya142.photoframe.app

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
 * Never visible. The kiosk follows Android's list of opened and closed screens to know that photos
 * are showing. When another screen of this app closes, its "closed" can come seconds late and hide
 * that the slideshow is back. Opening and closing this makes the slideshow the last one again.
 */
class NudgeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}
