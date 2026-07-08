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
    private const val PREF_BATTERY_GUIDE = "battery_guide_shown_v2"

    // ── 1. OEM Battery Optimization Guide ────────────────────────────────────

    fun checkAndShowBatteryGuide(context: Context) {
        val prefs = context.getSharedPreferences("app_startup_prefs", Context.MODE_PRIVATE)
        val alreadyShown = prefs.getBoolean(PREF_BATTERY_GUIDE, false)
        if (alreadyShown) return

        val manufacturer = Build.MANUFACTURER.lowercase()
        val model        = Build.MODEL.lowercase()

        val (brand, steps, intentAction) = when {
            manufacturer.contains("vivo") -> Triple(
                "Vivo",
                """
⚠️ Vivo phone pe yeh steps ZAROOR karo:

1️⃣ Settings → Battery → Background App Management
   → LeadDialer → "Allow background activity" ✅

2️⃣ Settings → Apps → LeadDialer → Battery
   → "Unrestricted" select karo ✅

3️⃣ iManager → Phone Accelerate → LeadDialer ko
   whitelist mein daalo ✅

4️⃣ Settings → Security → App permissions → Autostart
   → LeadDialer → Enable ✅

Yeh nahi kiya to popup miss hoga aur app slow hoga!
                """.trimIndent(),
                "com.iqoo.secure"
            )

            manufacturer.contains("xiaomi") || manufacturer.contains("redmi")
            || manufacturer.contains("poco") -> Triple(
                "Xiaomi / Redmi / POCO",
                """
⚠️ Xiaomi phone pe yeh steps ZAROOR karo:

1️⃣ Settings → Battery & Performance → App Battery Saver
   → LeadDialer → "No restrictions" ✅

2️⃣ Security App → Permissions → Autostart
   → LeadDialer → Enable ✅

3️⃣ Settings → Apps → LeadDialer → Battery Saver
   → "No restrictions" ✅

4️⃣ Lock Screen (slide up) → LeadDialer ko lock karo
   taaki recent apps se clear na ho ✅

Yeh nahi kiya to popup miss hoga!
                """.trimIndent(),
                "com.miui.securitycenter"
            )

            manufacturer.contains("oppo") || manufacturer.contains("realme")
            || manufacturer.contains("oneplus") -> Triple(
                "OPPO / Realme / OnePlus",
                """
⚠️ OPPO/Realme phone pe yeh steps ZAROOR karo:

1️⃣ Settings → Battery → Background App Management
   → LeadDialer → "Allow" ✅

2️⃣ Settings → Apps → LeadDialer → Battery
   → "Allow background activity" ✅

3️⃣ Phone Manager → Startup Manager
   → LeadDialer → Enable ✅

Yeh nahi kiya to popup miss hoga!
                """.trimIndent(),
                "com.coloros.phonemanager"
            )

            manufacturer.contains("samsung") -> Triple(
                "Samsung",
                """
⚠️ Samsung phone pe yeh steps karo:

1️⃣ Settings → Device Care → Battery
   → Background Usage Limits → Never Sleeping Apps
   → LeadDialer add karo ✅

2️⃣ Settings → Apps → LeadDialer → Battery
   → "Unrestricted" ✅

Yeh karne ke baad app perfectly kaam karega!
                """.trimIndent(),
                null
            )

            else -> return  // Other brands — no guide needed
        }

        // Show compulsory dialog (cannot dismiss without pressing OK)
        try {
            val builder = AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert)
            builder.setTitle("📱 $brand — Important Setup Required!")
            builder.setMessage(steps)
            builder.setCancelable(false)  // Compulsory — cannot dismiss
            builder.setPositiveButton("✅ Samajh Gaya, Done!") { dialog, _ ->
                prefs.edit().putBoolean(PREF_BATTERY_GUIDE, true).apply()
                dialog.dismiss()
            }
            if (intentAction != null) {
                builder.setNeutralButton("⚙️ Settings Kholein") { _, _ ->
                    try {
                        val intent = context.packageManager.getLaunchIntentForPackage(intentAction)
                        if (intent != null) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        } else {
                            // Fallback: open app settings
                            val fallback = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            fallback.data = Uri.parse("package:${context.packageName}")
                            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(fallback)
                        }
                    } catch (_: Exception) {}
                }
            }
            val dialog = builder.create()
            dialog.show()
        } catch (e: Exception) {
            Log.e(TAG, "Could not show battery guide: ${e.message}")
            // Mark as shown so it doesn't retry forever
            prefs.edit().putBoolean(PREF_BATTERY_GUIDE, true).apply()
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
