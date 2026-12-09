package com.freefcc.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts the FCC keepalive service after a reboot when keepalive was left on.
 *
 * The persistent keepalive flag survives reboot in SharedPreferences, while
 * Android kills every app process. This receiver starts the foreground
 * service again only when that flag is set.
 *
 * RECEIVE_BOOT_COMPLETED is a normal (install-time) permission, so no runtime
 * request is needed.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        if (FccKeepaliveService.isRunningFlagSet(context)) {
            FccKeepaliveService.start(context)
        }
    }
}