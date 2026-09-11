package com.adyapan.leaddialer

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * CallDurationHealWorker — LAST SAFETY NET for call duration accuracy.
 *
 * Problem: On Vivo/OPPO/Xiaomi with aggressive battery optimization,
 * IncomingCallReceiver (which updates duration on call end) can get killed.
 * This leaves the preliminary record with duration=0 in Room DB + Firebase.
 * Founder sees 0 → thinks employee didn't work → employee in trouble.
 *
 * Solution: WorkManager is guaranteed to run even after app is killed.
 * Scheduled 5 minutes after every call initiation.
 * Reads CallLog, finds the call, updates DB + Firebase with correct duration.
 *
 * Flow:
 * Employee calls → CallManager.onCallInitiated() → scheduleHealWorker()
 *                                                         ↓
 *                                               5 min later (even if app killed)
 *                                                         ↓
 *                                           CallDurationHealWorker.doWork()
 *                                                         ↓
 *                              Find record in DB → if duration=0 → fix from CallLog ✅
 */
class CallDurationHealWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG       = "CallDurationHealWorker"
        const val KEY_PHONE         = "phone"
        const val KEY_START_TIME    = "start_time"
        const val KEY_LEAD_NAME     = "lead_name"

        /**
         * Schedule a heal job 5 minutes after call starts.
         * WorkManager guarantees execution even if app is killed.
         */
        fun schedule(context: Context, phone: String, name: String, startTime: Long) {
            val data = workDataOf(
                KEY_PHONE      to phone,
                KEY_START_TIME to startTime,
                KEY_LEAD_NAME  to name
            )
            val uniqueWorkName = "call_heal_${phone}_$startTime"
            val request = OneTimeWorkRequestBuilder<CallDurationHealWorker>()
                .setInitialDelay(1, TimeUnit.MINUTES)   // Run 1 min after call — fast auto-save if popup missed
                .setInputData(data)
                .addTag(uniqueWorkName)
                .build()

            // Use enqueueUniqueWork to prevent duplicate heal workers for same call
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueWorkName,
                androidx.work.ExistingWorkPolicy.KEEP,
                request
            )
            Log.d(TAG, "Scheduled unique heal job for $phone in 1 min")
        }

        /**
         * Cancel any pending heal job for this phone+time (call was already handled).
         */
        fun cancel(context: Context, phone: String, startTime: Long) {
            WorkManager.getInstance(context)
                .cancelAllWorkByTag("call_heal_${phone}_$startTime")
            Log.d(TAG, "Cancelled heal job for $phone (already handled)")
        }
    }

    override suspend fun doWork(): Result {
        val phone     = inputData.getString(KEY_PHONE)     ?: return Result.failure()
        val startTime = inputData.getLong(KEY_START_TIME, 0L)
        val name      = inputData.getString(KEY_LEAD_NAME) ?: ""

        if (phone.isBlank() || startTime == 0L) return Result.failure()

        Log.d(TAG, "Heal worker running for $phone (started at $startTime)")

        return try {
            val dao        = AppDatabase.getInstance(context).callRecordDao()
            val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)

            // Check if record still has duration=0 (wasn't fixed by IncomingCallReceiver)
            val existing = dao.getByPhoneAndTime(cleanPhone, startTime)
            if (existing != null && existing.duration > 0L) {
                Log.d(TAG, "Record already has duration=${existing.duration}s — no fix needed ✅")
                return Result.success()
            }

            // Record still has duration=0 — read from CallLog
            val callLogDuration = readCallLogDuration(phone, startTime)

            if (callLogDuration != null && callLogDuration >= 0L) {
                val newStatus = when {
                    callLogDuration > 0L -> if (existing?.status == "Not Connected" ||
                                                 existing?.status == "Pending"      ||
                                                 existing?.status == "Dialed"       ||
                                                 existing == null) "Dialed"
                                           else existing.status
                    else                 -> "Not Connected"
                }

                // Update Room DB
                if (existing != null) {
                    dao.updateDurationAndStatus(cleanPhone, startTime, callLogDuration, newStatus)
                } else {
                    // Preliminary record missing (storage issue) — insert fresh
                    dao.insert(CallRecord(
                        phone     = phone,
                        name      = name,
                        duration  = callLogDuration,
                        calledAt  = startTime,
                        status    = newStatus
                    ))
                }
                Log.d(TAG, "Heal worker fixed: $phone duration=${callLogDuration}s status=$newStatus ✅")

                // Push to Firebase RTDB
                try {
                    FirestoreSource.saveCallRecord(
                        CallRecord(phone = phone, name = name,
                            duration = callLogDuration, calledAt = startTime,
                            status   = newStatus)
                    )
                    Log.d(TAG, "Firebase updated by heal worker ✅")
                } catch (fe: Exception) {
                    Log.w(TAG, "Firebase push failed (will retry): ${fe.message}")
                }

            } else {
                // CallLog has no entry — call might have been made without connecting
                // Mark as Not Connected with duration=0 (better than leaving as is)
                if (existing != null && existing.status == "Dialed") {
                    dao.updateDurationAndStatus(cleanPhone, startTime, 0L, "Not Connected")
                    Log.d(TAG, "No CallLog entry — marked as Not Connected for $phone")
                }
            }

            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Heal worker error: ${e.message}")
            Result.retry()   // Retry once on failure
        }
    }

    /**
     * Read call duration from Android CallLog.
     * Returns null if no entry found, 0 if found but not answered, >0 if answered.
     */
    private fun readCallLogDuration(phone: String, startTime: Long): Long? {
        val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
        return try {
            val cursor = context.contentResolver.query(
                android.provider.CallLog.Calls.CONTENT_URI,
                arrayOf(
                    android.provider.CallLog.Calls.NUMBER,
                    android.provider.CallLog.Calls.DATE,
                    android.provider.CallLog.Calls.DURATION,
                    android.provider.CallLog.Calls.TYPE
                ),
                "${android.provider.CallLog.Calls.DATE} >= ? AND ${android.provider.CallLog.Calls.DATE} <= ?",
                arrayOf(
                    (startTime - 60_000L).toString(),        // -1 min
                    (startTime + 3_600_000L).toString()      // +1 hour max call length
                ),
                "${android.provider.CallLog.Calls.DATE} ASC LIMIT 5"
            )
            var result: Long? = null
            cursor?.use {
                while (it.moveToNext()) {
                    val numIdx  = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                    val durIdx  = it.getColumnIndex(android.provider.CallLog.Calls.DURATION)
                    val typeIdx = it.getColumnIndex(android.provider.CallLog.Calls.TYPE)
                    if (numIdx < 0 || durIdx < 0 || typeIdx < 0) continue
                    val logNum   = (it.getString(numIdx) ?: "").filter { c -> c.isDigit() }.takeLast(10)
                    val callType = it.getInt(typeIdx)
                    val isOut    = callType == android.provider.CallLog.Calls.OUTGOING_TYPE
                    val isIn     = callType == android.provider.CallLog.Calls.INCOMING_TYPE
                    if ((!isOut && !isIn) || logNum != cleanPhone) continue
                    result = it.getLong(durIdx)
                    break
                }
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "readCallLogDuration error: ${e.message}")
            null
        }
    }
}
