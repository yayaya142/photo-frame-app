package io.github.yayaya142.photoframe.system

import android.app.Activity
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
}

/**
 * Never visible. The kiosk follows Android's list of opened and closed screens to know that photos
 * are showing. When the settings close, their "closed" comes last and hides that the slideshow is
 * back. Opening and closing this makes the slideshow the last one again.
 */
class NudgeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}
