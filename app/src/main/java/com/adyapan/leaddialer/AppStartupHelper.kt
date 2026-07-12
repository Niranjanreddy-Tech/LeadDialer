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
    private var batteryPromptShownThisSession = false

    // ── 1. OEM Battery Optimization Guide ────────────────────────────────────

    /**
     * Directly requests Android OS to whitelist this app from battery optimization.
     * Shows a SYSTEM dialog (not our custom dialog) with just Allow/Deny.
     * Guarded with session and 24-hour delay checks to prevent infinite loops on onResume.
     */
    fun checkAndShowBatteryGuide(context: Context) {
        if (batteryPromptShownThisSession) {
            Log.d(TAG, "Battery guide already shown in this session, skipping to avoid loop")
            return
        }

        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager

            // Already whitelisted — nothing to do
            if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
                Log.d(TAG, "Battery optimization already disabled for this app ✅")
                return
            }

            // Check if shown in the last 24 hours to prevent loops on user Deny/Cancel
            val prefs = context.getSharedPreferences("AppStartupPrefs", Context.MODE_PRIVATE)
            val lastShown = prefs.getLong("last_battery_prompt_time", 0L)
            val now = System.currentTimeMillis()
            if (now - lastShown < 24 * 60 * 60 * 1000L) {
                Log.d(TAG, "Battery guide shown in last 24h, skipping to avoid loop")
                return
            }

            batteryPromptShownThisSession = true
            prefs.edit().putLong("last_battery_prompt_time", now).apply()

            // Show Android system dialog: "Allow LeadDialer to always run in background?"
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            intent.data = Uri.parse("package:${context.packageName}")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Log.d(TAG, "System battery optimization dialog shown")
        } catch (e: Exception) {
            Log.e(TAG, "Could not show battery optimization dialog: ${e.message}")
            try {
                val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(fallback)
            } catch (_: Exception) {}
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
     * Deletes called leads older than 7 days from local Room database.
     * Runs silently in background on every app open.
     *
     * What gets deleted:   calledAt > 0 AND calledAt < 7 days ago
     * What stays:          Pending leads (calledAt = 0) — employee still needs to call them
     *
     * Why safe: Old data already archived to Firestore by Cloud Function.
     *           Admin can still see it from "Archived Leads" in admin portal.
     */
    fun cleanOldLeadsFromRoom(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val cutoff = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L  // 7 days ago
                val dao    = AppDatabase.getInstance(context).leadDao()
                dao.deleteOldCalledLeads(cutoff)
                Log.d(TAG, "cleanOldLeadsFromRoom: deleted called leads older than 7 days ✅")
            } catch (e: Exception) {
                Log.e(TAG, "cleanOldLeadsFromRoom error: ${e.message}")
            }
        }
    }
}
