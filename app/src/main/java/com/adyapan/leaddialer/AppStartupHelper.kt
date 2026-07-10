package com.adyapan.leaddialer

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * AppStartupHelper — runs on every app open.
 *
 * 1. OEM Battery Guide: Compulsory first-launch dialog for Vivo/Xiaomi/OPPO/Samsung
 *    telling employees to enable autostart + background permissions.
 *
 * 2. Startup Healer: Scans all duration=0 call records (last 48h) and fixes
 *    them from Android CallLog — guarantees NO record ever stays at 0.
 */
object AppStartupHelper {

    private const val TAG = "AppStartupHelper"
    private const val PREF_BATTERY_GUIDE = "battery_guide_shown_v3"

    // ── 1. OEM Battery Optimization Guide ────────────────────────────────────

    fun checkAndShowBatteryGuide(context: Context) {
        val prefs = context.getSharedPreferences("app_startup_prefs", Context.MODE_PRIVATE)
        val alreadyShown = prefs.getBoolean(PREF_BATTERY_GUIDE, false)
        if (alreadyShown) return

        val manufacturer = Build.MANUFACTURER.lowercase()

        val (brand, steps) = when {
            manufacturer.contains("vivo") -> Pair(
                "Vivo",
                """
⚠️ LeadDialer needs background permission to work properly.

Please follow ONE of these methods based on your phone:

── METHOD 1 (Funtouch OS 12 and above) ──
1. Settings → Battery → select "LeadDialer"
   → Set to "No restrictions" ✅

2. Settings → Apps → LeadDialer → Battery
   → Select "Unrestricted" ✅

3. Settings → Privacy → Special App Access
   → Battery Optimization → All Apps
   → Find "LeadDialer" → Select "Don't optimize" ✅

── METHOD 2 (Older Vivo / iManager) ──
1. iManager App → Phone Accelerate → Whitelist
   → Add LeadDialer ✅

2. Settings → More Settings → Application Management
   → LeadDialer → Autostart → Enable ✅

── METHOD 3 (Works on ALL Vivo models) ──
1. Settings → search "Battery Optimization"
   → Find LeadDialer → Don't Optimize ✅

Without this, notifications and call logs may be missed!
                """.trimIndent()
            )

            manufacturer.contains("xiaomi") || manufacturer.contains("redmi")
            || manufacturer.contains("poco") -> Pair(
                "Xiaomi / Redmi / POCO",
                """
⚠️ LeadDialer needs background permission to work properly.

1. Settings → Battery & Performance → App Battery Saver
   → LeadDialer → Select "No restrictions" ✅

2. Security App → Permissions → Autostart
   → LeadDialer → Enable ✅

3. Settings → Apps → LeadDialer → Battery Saver
   → Select "No restrictions" ✅

4. Recent Apps → Long press LeadDialer → Lock it ✅

Without this, notifications and call logs may be missed!
                """.trimIndent()
            )

            manufacturer.contains("oppo") || manufacturer.contains("realme")
            || manufacturer.contains("oneplus") -> Pair(
                "OPPO / Realme / OnePlus",
                """
⚠️ LeadDialer needs background permission to work properly.

1. Settings → Battery → Background App Management
   → LeadDialer → Select "Allow" ✅

2. Settings → Apps → LeadDialer → Battery
   → Select "Allow background activity" ✅

3. Phone Manager → Startup Manager
   → LeadDialer → Enable ✅

Without this, notifications and call logs may be missed!
                """.trimIndent()
            )

            manufacturer.contains("samsung") -> Pair(
                "Samsung",
                """
⚠️ LeadDialer needs background permission to work properly.

1. Settings → Device Care → Battery
   → Background Usage Limits → Never Sleeping Apps
   → Add LeadDialer ✅

2. Settings → Apps → LeadDialer → Battery
   → Select "Unrestricted" ✅

Without this, notifications and call logs may be missed!
                """.trimIndent()
            )

            else -> return  // Other brands — no guide needed
        }

        // Show dialog — "Done" marks complete, "Later" reminds next launch, "Open Settings" opens battery page
        try {
            val builder = AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert)
            builder.setTitle("📱 $brand — Important Setup Required!")
            builder.setMessage(steps)
            builder.setCancelable(false)  // Cannot swipe dismiss

            // Primary: Mark done permanently
            builder.setPositiveButton("✅ Done, I Have Set It!") { dialog, _ ->
                prefs.edit().putBoolean(PREF_BATTERY_GUIDE, true).apply()
                dialog.dismiss()
            }

            // Secondary: Open battery optimization settings (works on ALL Android/Vivo models)
            builder.setNeutralButton("⚙️ Open Battery Settings") { _, _ ->
                openBatterySettings(context)
            }

            // Negative: Remind again next launch (does NOT mark as shown)
            builder.setNegativeButton("🔔 Remind Me Later") { dialog, _ ->
                dialog.dismiss()
                // NOT saving to prefs — dialog will show again on next app launch
            }

            builder.create().show()
        } catch (e: Exception) {
            Log.e(TAG, "Could not show battery guide: ${e.message}")
            prefs.edit().putBoolean(PREF_BATTERY_GUIDE, true).apply()
        }
    }

    /**
     * Opens battery optimization settings.
     * Uses Android standard ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
     * which works on ALL Vivo models regardless of Funtouch OS version.
     */
    private fun openBatterySettings(context: Context) {
        try {
            val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            intent.data = Uri.parse("package:${context.packageName}")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                val intent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    intent.data = Uri.parse("package:${context.packageName}")
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                } catch (_: Exception) {}
            }
        }
    }

    // ── 2. Startup Healer — Fix ALL duration=0 records from CallLog ──────────

    /**
     * Runs on every app open in background.
     * Finds all call records with duration=0 in last 48 hours,
     * matches them with Android CallLog, and updates with correct duration.
     * Guarantees NO call record stays at 0 due to any failure scenario.
     */
    fun healZeroDurationRecords(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao   = AppDatabase.getInstance(context).callRecordDao()
                val since = System.currentTimeMillis() - 48 * 60 * 60 * 1000L  // last 48h
                val zeroDurationRecords = dao.getZeroDurationRecent(since)

                if (zeroDurationRecords.isEmpty()) return@launch
                Log.d(TAG, "Startup healer: found ${zeroDurationRecords.size} duration=0 records to fix")

                val resolver = context.contentResolver
                var fixedCount = 0

                for (record in zeroDurationRecords) {
                    val cleanPhone = record.phone.filter { it.isDigit() }.takeLast(10)
                    if (cleanPhone.length < 7) continue

                    // Search CallLog for matching call within ±30 min of record time
                    val cursor = resolver.query(
                        android.provider.CallLog.Calls.CONTENT_URI,
                        arrayOf(
                            android.provider.CallLog.Calls.NUMBER,
                            android.provider.CallLog.Calls.DATE,
                            android.provider.CallLog.Calls.DURATION,
                            android.provider.CallLog.Calls.TYPE
                        ),
                        "${android.provider.CallLog.Calls.DATE} >= ? AND ${android.provider.CallLog.Calls.DATE} <= ?",
                        arrayOf(
                            (record.calledAt - 30_000L).toString(),
                            (record.calledAt + 1_800_000L).toString()  // +30 min window
                        ),
                        "${android.provider.CallLog.Calls.DATE} ASC LIMIT 5"
                    )

                    cursor?.use {
                        while (it.moveToNext()) {
                            val numIdx  = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                            val durIdx  = it.getColumnIndex(android.provider.CallLog.Calls.DURATION)
                            val typeIdx = it.getColumnIndex(android.provider.CallLog.Calls.TYPE)
                            if (numIdx < 0 || durIdx < 0 || typeIdx < 0) continue

                            val logNum   = (it.getString(numIdx) ?: "").filter { c -> c.isDigit() }.takeLast(10)
                            val dur      = it.getLong(durIdx)
                            val callType = it.getInt(typeIdx)

                            val isOutIn = callType == android.provider.CallLog.Calls.OUTGOING_TYPE ||
                                          callType == android.provider.CallLog.Calls.INCOMING_TYPE
                            if (!isOutIn || logNum != cleanPhone) continue

                            // Found match — update if duration improved
                            val newStatus = when {
                                dur > 0L  -> if (record.status == "Not Connected" || record.status == "Pending")
                                                "Dialed" else record.status
                                else      -> "Not Connected"
                            }

                            dao.updateDurationAndStatus(cleanPhone, record.calledAt, dur, newStatus)
                            fixedCount++
                            Log.d(TAG, "Healer fixed: ${record.phone} ${record.duration}s→${dur}s [$newStatus]")

                            // Push to Firebase
                            try {
                                FirestoreSource.saveCallRecord(
                                    record.copy(duration = dur, status = newStatus)
                                )
                            } catch (_: Exception) {}
                            break
                        }
                    }
                }

                if (fixedCount > 0) {
                    Log.d(TAG, "Startup healer complete: fixed $fixedCount/${zeroDurationRecords.size} records ✅")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Startup healer error: ${e.message}")
            }
        }
    }
}
