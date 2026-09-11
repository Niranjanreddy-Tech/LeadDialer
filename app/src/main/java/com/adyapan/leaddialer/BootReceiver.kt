package com.adyapan.leaddialer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.auth.FirebaseAuth

/**
 * BootReceiver — phone restart hone ke baad CallMonitorService apne aap start ho jaati hai.
 * Bina is receiver ke, reboot ke baad popup kaam nahi karta jab tak employee app nahi khole.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        Log.d(TAG, "Device rebooted — checking if user is logged in to restart CallMonitorService")

        // Sirf tab service start karo jab employee logged in ho
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Log.d(TAG, "No logged-in user — skipping service start after boot")
            return
        }

        Log.d(TAG, "User logged in (${user.email}) — starting CallMonitorService after reboot")
        try {
            CallMonitorService.start(context)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start CallMonitorService after boot: ${e.message}")
        }
    }
}
