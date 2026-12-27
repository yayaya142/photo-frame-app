package io.github.yayaya142.photoframe.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.yayaya142.photoframe.app
import io.github.yayaya142.photoframe.show.SlideshowActivity

/**
 * Opens the frame after a reboot or an update, when the user asked for it. Android lets an app open
 * itself from the background only with the "display over other apps" permission.
 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.app.prefs
        // The kiosk knows whether photos or its dashboard belong on the screen.
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Kiosk.isInCharge(context)) return
        if (!prefs.startOnBoot || prefs.source == null || !Settings.canDrawOverlays(context)) return
        context.startActivity(Intent(context, SlideshowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
