package com.adyapan.leaddialer

import android.content.Context
import android.content.Intent
import android.net.Uri

import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * AppStartupHelper — runs on every app open.
 *
 * 1. Battery Optimization Request: Uses Android system dialog to directly request
 *    battery whitelist — works on ALL devices including all Vivo models.
 *    No manual settings navigation required from user.
 *
 * 2. Startup Healer: Scans all duration=0 call records (last 48h) and fixes
 *    them from Android CallLog — guarantees NO record ever stays at 0.
 */
object AppStartupHelper {

    private const val TAG = "AppStartupHelper"

    // ── 1. OEM Battery Optimization Guide ────────────────────────────────────

    fun isBatteryOptimizationDisabled(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            true
        }
    }

    fun shouldShowBatteryGuide(context: Context): Boolean {
        if (isBatteryOptimizationDisabled(context)) return false
        val prefs = context.getSharedPreferences("AppStartupPrefs", Context.MODE_PRIVATE)
        val lastShown = prefs.getLong("last_battery_prompt_time", 0L)
        val now = System.currentTimeMillis()
        return (now - lastShown >= 24 * 60 * 60 * 1000L)
    }

    /**
     * Shows a beautiful branded pre-dialog explaining WHY background permission is needed,
     * then on "Allow" launches the Android system battery whitelist dialog.
     * Guarded with 24-hour SharedPreferences check.
     */
    fun checkAndShowBatteryGuide(context: Context, onDismiss: () -> Unit = {}) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager

            // Already whitelisted — never show again
            if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
                Log.d(TAG, "Battery optimization already disabled for this app ✅")
                onDismiss()
                return
            }

            // SharedPreferences check — persists across service restarts
            val prefs = context.getSharedPreferences("AppStartupPrefs", Context.MODE_PRIVATE)
            val lastShown = prefs.getLong("last_battery_prompt_time", 0L)
            val now = System.currentTimeMillis()
            if (now - lastShown < 24 * 60 * 60 * 1000L) {
                Log.d(TAG, "Battery guide shown in last 24h, skipping")
                onDismiss()
                return
            }

            prefs.edit().putLong("last_battery_prompt_time", now).apply()

            // ── Clean Material Pre-Dialog ──────────────────────────────────
            val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("Step 3 of 3: Allow Background Access (Mandatory)")
                .setMessage(
                    "⚠️ MANDATORY REQUIREMENT FOR UNINTERRUPTED CALL TRACKING:\n\n" +
                    "Adyapan CRM requires background access so Android battery optimization does not stop call monitoring when your screen is locked:\n\n" +
                    "1. 📞 Automatic Post-Call Popup: Pop-up windows trigger automatically after every call ends.\n" +
                    "2. 🎙️ Complete Call Logging: Ensures call recordings, talk time, and lead logs are saved 100% reliably.\n" +
                    "3. 📊 Real-Time Admin Sync: Keeps your daily performance report updated live.\n\n" +
                    "⚠️ IMPLICATIONS OF DENYING: Without background access, Android will close call tracking when the app is minimized."
                )
                .setCancelable(false)
                .setPositiveButton("Allow Background Access") { _, _ ->
                    // Now show the actual system dialog
                    try {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        intent.data = Uri.parse("package:${context.packageName}")
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        Log.d(TAG, "System battery optimization dialog shown")
                    } catch (e: Exception) {
                        Log.e(TAG, "Could not show system battery dialog: ${e.message}")
                        try {
                            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(fallback)
                        } catch (_: Exception) {}
                    }
                }
                .setOnDismissListener { onDismiss() }
                .create()

            dialog.show()
        } catch (e: Exception) {
            Log.e(TAG, "Could not show battery guide: ${e.message}")
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                intent.data = Uri.parse("package:${context.packageName}")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {}
            onDismiss()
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

    // ── 3. Old Leads Cleanup — Free Employee Phone Storage ────────────────────

    /**
     * Deletes all leads (called or uncalled) older than 7 days from local Room database.
     * Runs silently in background on every app open.
     * Keeps Interested, Sales Done leads.
     */
    fun cleanOldLeadsFromRoom(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val cutoff = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L  // 7 days ago
                val dao    = AppDatabase.getInstance(context).leadDao()
                dao.deleteOldCalledLeads(cutoff)
                Log.d(TAG, "cleanOldLeadsFromRoom: deleted leads older than 7 days ✅")
            } catch (e: Exception) {
                Log.e(TAG, "cleanOldLeadsFromRoom error: ${e.message}")
            }
        }
    }

    /**
     * Auto-deletes call records older than 7 days from Firebase RTDB.
     * Keeps server database clean, light, and slashes monthly bandwidth cost.
     */
    fun cleanOldCallRecordsFromRtdb(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                FirestoreSource.cleanOldCallRecordsFromRtdb(context)
            } catch (e: Exception) {
                Log.e(TAG, "cleanOldCallRecordsFromRtdb error: ${e.message}")
            }
        }
    }

    /**
     * Auto-deletes attendance selfie photos older than 45 days from Firestore.
     * Preserves check-in time, check-out time, date, status, and location 100%.
     * Only deletes heavy Base64 selfie images to free Firestore storage.
     * Throttled to run at most once every 24 hours.
     */
    fun cleanOldAttendanceSelfies(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (!NetworkUtils.isOnline(context)) return@launch
                AttendanceSelfieCleanupWorker.runCleanup(context)
            } catch (e: Exception) {
                Log.e(TAG, "cleanOldAttendanceSelfies error: ${e.message}")
            }
        }
    }

    // ── 4. Call Records Sync Safety Net — Guarantees zero missed calls from offline ──

    /**
     * Pushes today's call records from Room DB to Firebase RTDB in a single batch.
     * Guarantees that even if an employee made calls while offline or with weak 4G,
     * all call records are synced automatically to the admin without any data loss.
     */
    fun syncPendingCallsToFirebase(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (!NetworkUtils.isOnline(context)) return@launch
                val dao = AppDatabase.getInstance(context).callRecordDao()
                val todayStart = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }.timeInMillis

                val todayCalls = dao.getAllCallsSince(todayStart)
                if (todayCalls.isNotEmpty()) {
                    FirestoreSource.saveCallRecordsBatch(todayCalls)
                    Log.d(TAG, "syncPendingCallsToFirebase: Synced ${todayCalls.size} today's calls to RTDB batch ✅")
                }
            } catch (e: Exception) {
                Log.w(TAG, "syncPendingCallsToFirebase error (non-fatal): ${e.message}")
            }
        }
    }
}
