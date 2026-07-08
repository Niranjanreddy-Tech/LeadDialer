package com.adyapan.leaddialer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Handles both:
 *  1. Outgoing call state tracking (OFFHOOK → IDLE = real call ended → show popup)
 *  2. Incoming call lead lookup (show notification if caller is a known lead)
 *
 * Dual-SIM safe strategy:
 *  - KEY_PENDING (written by CallManager.onCallInitiated) is the AUTHORITATIVE flag
 *    that a call was launched from THIS app.
 *  - Some OEM dual-SIM phones (Xiaomi, Samsung, Realme) fire RINGING briefly BEFORE
 *    OFFHOOK even for outgoing calls (SIM picker causes this). We cannot rely on
 *    `wasRinging` alone to distinguish incoming vs outgoing.
 *  - Rule: if KEY_PENDING == true at OFFHOOK time → it is OUR outgoing call, period.
 *  - wasRinging is only used to suppress popup for pure incoming calls where
 *    KEY_PENDING was never set.
 */
class IncomingCallReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "IncomingCallReceiver"

        // Static — survive across short-lived BroadcastReceiver instances
        @Volatile private var lastState  = TelephonyManager.CALL_STATE_IDLE
        @Volatile private var incomingPopupShownForTimestamp = 0L
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val stateStr       = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""

        val currentState = when (stateStr) {
            TelephonyManager.EXTRA_STATE_RINGING -> TelephonyManager.CALL_STATE_RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> TelephonyManager.CALL_STATE_OFFHOOK
            else                                 -> TelephonyManager.CALL_STATE_IDLE
        }

        val prefs = context.getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
        val isPending = prefs.getBoolean(CallManager.KEY_PENDING, false)
        var wasRinging = prefs.getBoolean("was_ringing", false)
        var wasOffhook = prefs.getBoolean("was_offhook", false)

        Log.d(TAG, "State: $stateStr | last=$lastState | wasOffhook=$wasOffhook | wasRinging=$wasRinging | isPending=$isPending")

        when (currentState) {

            TelephonyManager.CALL_STATE_RINGING -> {
                wasRinging = true
                prefs.edit().putBoolean("was_ringing", true).apply()
                val isIncomingCall = prefs.getBoolean("is_incoming_call", false)

                // Show lead notification ONLY if this is a true incoming call (no outgoing pending call)
                if (!isPending || (isPending && isIncomingCall)) {
                    val savedPhone = prefs.getString("call_phone", "")
                    
                    if (incomingNumber.isNotBlank() && savedPhone != incomingNumber) {
                        // Trigger async database check. If it is a lead, SharedPreferences will be updated inside.
                        handleIncomingCall(context, incomingNumber)
                    }
                } else {
                    Log.d(TAG, "RINGING ignored for lead lookup — this is our outgoing call")
                }
            }

            TelephonyManager.CALL_STATE_OFFHOOK -> {
                wasOffhook = true
                prefs.edit().putBoolean("was_offhook", true).apply()

                // KEY DUAL-SIM FIX:
                // If KEY_PENDING is true → this OFFHOOK is for OUR outgoing call,
                // regardless of whether wasRinging was briefly set by the SIM picker.
                if (isPending) {
                    val alreadyConnected = prefs.getBoolean(CallManager.KEY_CONNECTED, false)
                    if (!alreadyConnected) {
                        val now = System.currentTimeMillis()
                        prefs.edit()
                            .putBoolean(CallManager.KEY_CONNECTED, true)
                            .putLong(CallManager.KEY_OFFHOOK_TIME, now)   // ← record real connect time
                            .apply()
                        Log.d(TAG, "OFFHOOK (our outgoing call, isPending=true) — KEY_CONNECTED=true, KEY_OFFHOOK_TIME=$now")
                    } else {
                        Log.d(TAG, "OFFHOOK ignored — call already connected (KEY_CONNECTED=true)")
                    }
                } else if (!wasRinging) {
                    // No KEY_PENDING and no RINGING → shouldn't happen, but handle defensively
                    Log.d(TAG, "OFFHOOK with no pending call and no ringing — ignoring")
                } else {
                    // Pure incoming call was answered — don't touch our outgoing call flags
                    Log.d(TAG, "OFFHOOK (incoming answered, no KEY_PENDING) — ignoring for outgoing tracking")
                }
            }

            TelephonyManager.CALL_STATE_IDLE -> {
                if (wasOffhook) {
                    val connected = prefs.getBoolean(CallManager.KEY_CONNECTED, false)

                    if (connected) {
                        // Our outgoing call ended — write actual end time
                        val actualEnd = System.currentTimeMillis()
                        prefs.edit()
                            .putLong(CallManager.KEY_ACTUAL_END, actualEnd)
                            .putBoolean(CallManager.KEY_CONNECTED, false)
                            .apply()
                        Log.d(TAG, "Outgoing call ended → KEY_ACTUAL_END written, launching popup")

                        // Step 1: Show popup IMMEDIATELY (no delay) — like before
                        CoroutineScope(Dispatchers.IO).launch {
                            launchCallPopup(context, prefs, actualEnd)
                        }

                        // Step 2: After 3s, silently re-read CallLog and correct DB
                        // OS takes 1-3s to write final DURATION — this catches it without
                        // delaying the popup. User sees popup fast + history is accurate.
                        CoroutineScope(Dispatchers.IO).launch {
                            kotlinx.coroutines.delay(3000L)
                            silentlyFixDurationFromCallLog(context, prefs, actualEnd)
                        }

                    } else {
                        // KEY_CONNECTED = false means either:
                        // (a) Race condition: handleIncomingCall() coroutine hadn't finished
                        //     before OFFHOOK fired, so KEY_CONNECTED was never set.
                        // (b) True edge case.
                        //
                        // FIX: If we have saved incoming lead info in prefs, use it directly
                        // rather than doing a Room DB lookup (which may fail if lead isn't synced).
                        val isIncomingLead = prefs.getBoolean("is_incoming_call", false)
                        val savedPhone     = prefs.getString("call_phone", "") ?: ""

                        if (isIncomingLead && savedPhone.isNotBlank()) {
                            // Incoming lead call — launch popup using saved lead prefs
                            val actualEnd = System.currentTimeMillis()
                            prefs.edit()
                                .putLong(CallManager.KEY_ACTUAL_END, actualEnd)
                                .putBoolean(CallManager.KEY_CONNECTED, false)
                                .apply()
                            Log.d(TAG, "IDLE: incoming lead (race-condition path) → launchCallPopup from prefs")
                            launchCallPopup(context, prefs, actualEnd)
                        } else {
                            // Unknown call ended — fall back to call log check
                            Log.d(TAG, "IDLE after OFFHOOK but KEY_CONNECTED=false — checking call log")
                            checkIncomingCallLogAndShowPopup(context)
                        }
                    }
                } else {
                    // IDLE without OFFHOOK = call rejected / SIM picker cancelled / missed call
                    Log.d(TAG, "IDLE without OFFHOOK — call never connected (SIM cancel / reject / missed)")
                    
                    val isIncoming = prefs.getBoolean("is_incoming_call", false)
                    if (isIncoming) {
                        // Missed incoming call - clean up state so it doesn't block future calls
                        prefs.edit()
                            .putBoolean(CallManager.KEY_PENDING, false)
                            .putBoolean("is_incoming_call", false)
                            .apply()
                        CallManager.callActive = false
                        Log.d(TAG, "Cleared pending state for missed incoming call")
                    } else {
                        // KEY_PENDING intentionally left so next real call attempt still works.
                        // No KEY_ACTUAL_END written → no popup. 
                    }
                }

                // Reset ALL call state flags on IDLE so the NEXT call from any number (including
                // same number) starts completely fresh. call_phone must be cleared here —
                // launchCallPopup() has already read it before reaching this block.
                prefs.edit()
                    .putBoolean("was_offhook", false)
                    .putBoolean("was_ringing", false)
                    .remove("call_phone")               // ← allow same number to call again
                    .putBoolean("is_incoming_call", false)
                    .apply()
            }
        }

        lastState = currentState
    }

    // ── Incoming call: look up lead and show notification ─────────────────────

    private fun handleIncomingCall(context: Context, rawNumber: String) {
        val cleanNumber = rawNumber.filter { it.isDigit() }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db   = AppDatabase.getInstance(context)
                val lead = db.leadDao().getAllOnce().firstOrNull { l ->
                    val stored = l.phone.filter { it.isDigit() }
                    stored.takeLast(10) == cleanNumber.takeLast(10)
                }

                if (lead != null) {
                    Log.d(TAG, "Lead found for incoming: ${lead.name}")
                    
                    // Save to SharedPreferences so the app knows a lead call is active and can show the popup when it ends
                    val prefs = context.getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
                    prefs.edit()
                        .putBoolean(CallManager.KEY_PENDING, true)
                        .putBoolean("is_incoming_call", true)
                        .putBoolean(CallManager.KEY_CONNECTED, false)
                        .putLong("call_start_time", System.currentTimeMillis())
                        .putString("call_phone", rawNumber)
                        .putString("call_name", lead.name)
                        .apply()
                        
                    CallManager.callActive = true

                    // Show a Toast over the incoming call screen
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            "ADYAPAN LEAD: ${lead.name}\n" +
                            "Status: ${lead.status.ifBlank { "Pending" }}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        
                        // Repeat toast so it stays on screen longer
                        kotlinx.coroutines.delay(2500)
                        android.widget.Toast.makeText(
                            context,
                            "ADYAPAN LEAD: ${lead.name}\n" +
                            "Status: ${lead.status.ifBlank { "Pending" }}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                    IncomingCallNotificationHelper.show(context, lead)
                } else {
                    Log.d(TAG, "No lead for incoming number: $rawNumber")
                }
            } catch (e: Exception) {
                Log.e(TAG, "handleIncomingCall error: ${e.message}")
            }
        }
    }

    /**
     * Dual-SIM safety check: if the OFFHOOK→IDLE was less than 2s, it was a SIM picker
     * false trigger — reset timing keys and keep KEY_PENDING armed for the real call.
     * Otherwise, build a CallRecord and launch CallPopupActivity immediately.
     */
    private fun launchCallPopup(context: Context, prefs: android.content.SharedPreferences, actualEnd: Long) {
        val offhookTime = prefs.getLong(CallManager.KEY_OFFHOOK_TIME, 0L)
        val startTime   = prefs.getLong("call_start_time", 0L)
        val phone       = prefs.getString("call_phone", "") ?: ""
        val name        = prefs.getString("call_name",  "") ?: ""

        val connectedMs = if (offhookTime > 0L) actualEnd - offhookTime
                          else actualEnd - startTime

        val isIncoming  = prefs.getBoolean("is_incoming_call", false)

        // Dual-SIM false trigger: SIM picker OFFHOOK→IDLE < 1s — ignore (for OUTGOING only)
        // Threshold reduced from 2s → 1s to avoid accidentally resetting real short calls
        if (!isIncoming && connectedMs < 1000L) {
            Log.d(TAG, "Connected duration ${connectedMs}ms < 1s — dual-SIM false trigger, resetting timings only")
            prefs.edit()
                .putLong(CallManager.KEY_ACTUAL_END, 0L)
                .putLong(CallManager.KEY_OFFHOOK_TIME, 0L)
                .putBoolean(CallManager.KEY_CONNECTED, false)
                .apply()

            // Remove the preliminary auto-log record since this was a false trigger
            if (phone.isNotBlank()) {
                val callStartTime = prefs.getLong("call_start_time", 0L)
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val dao = AppDatabase.getInstance(context).callRecordDao()
                        dao.deleteByPhoneAndTime(phone.filter { it.isDigit() }, callStartTime)
                        Log.d(TAG, "AUTO-LOG: false-trigger record deleted for $phone")
                    } catch (e: Exception) {
                        Log.w(TAG, "AUTO-LOG: could not delete false-trigger record: ${e.message}")
                    }
                }
            }
            return
        }

        // ── Duration: CallLog is MOST ACCURATE — use it as primary source ────────
        // The OS telephony layer counts duration from actual connection.
        // callLogDuration == null  → no CallLog entry yet (use fallback calc)
        // callLogDuration == 0     → OS confirmed call NOT answered (show 0, not ring time)
        // callLogDuration > 0      → real talk time ✅
        val callLogDuration = getCallLogDuration(context, phone, startTime, actualEnd)
        val duration = when {
            callLogDuration != null && callLogDuration > 0 -> {
                // Call was answered — use exact OS-measured talk time
                Log.d(TAG, "Duration from CallLog: ${callLogDuration}s (ring calc was ${connectedMs/1000}s)")
                callLogDuration
            }
            callLogDuration != null && callLogDuration == 0L -> {
                // CallLog found BUT duration=0 → call was NOT answered (rejected/no answer)
                // Do NOT use ring time as duration — show 0 correctly
                Log.d(TAG, "CallLog duration=0 → call not answered, setting 0 (ring was ${connectedMs/1000}s)")
                0L
            }
            else -> {
                // No CallLog entry found at all — use calculated as last resort
                Log.d(TAG, "No CallLog entry found — fallback calc: ${connectedMs/1000}s")
                (connectedMs / 1000).coerceAtLeast(0L)
            }
        }

        // Auto-set status for unanswered calls
        val autoStatus = if (duration == 0L) "Not Connected" else "Pending"

        val calledAt    = if (startTime > 0L) startTime else actualEnd - (duration * 1000)
        val timeFmt     = SimpleDateFormat("hh:mm a", Locale.getDefault())
        val calledAtStr = timeFmt.format(Date(calledAt))

        Log.d(TAG, "Call ended: name=$name phone=$phone duration=${duration}s status=$autoStatus calledAt=$calledAtStr")

        val record = CallRecord(
            phone     = phone,
            name      = name,
            duration  = duration,
            calledAt  = calledAt,
            status    = autoStatus
        )

        // ── AUTO-LOG + POPUP: Sequential — DB saved BEFORE popup fires ────────────
        // CRITICAL: DB update runs FIRST, popup fires AFTER.
        // Old code: DB update (async) || popup (async) → race condition
        //           Employee skips popup before DB update finishes → duration=0 ❌
        // New code: DB update (await) → popup → employee skips → duration already saved ✅
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao        = AppDatabase.getInstance(context).callRecordDao()
                val cleanPhone = phone.filter { it.isDigit() }

                // 1. Update Room DB with correct duration — wait for completion
                dao.updateDurationAndStatus(cleanPhone, calledAt, duration, autoStatus)
                Log.d(TAG, "AUTO-LOG: DB updated duration=${duration}s status=$autoStatus for $name ✅")

                // 2. Push to Firebase RTDB immediately (offline queue handles no-internet)
                try {
                    FirestoreSource.saveCallRecord(record.copy(status = autoStatus))
                } catch (fe: Exception) {
                    Log.w(TAG, "AUTO-LOG: Firebase push failed (will retry on next sync): ${fe.message}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "AUTO-LOG: DB update failed: ${e.message}")
            }

            // 3. Show popup ONLY for answered calls (duration > 0)
            //    Unanswered calls are silently logged as "Not Connected" — no popup needed
            if (duration > 0L) {
                CallPopupNotifier.show(context, record, calledAtStr)
                Log.d(TAG, "Popup fired for ${record.name} | ${record.duration}s ✅")
            } else {
                Log.d(TAG, "Unanswered call — no popup, logged as Not Connected ✅")
            }
        }
    }

    /**
     * Runs 3 seconds after popup fires to silently correct the DB duration.
     * The OS may not have written CallLog.DURATION yet when popup fired (race condition).
     * This catches the correct duration and updates DB + Firebase silently.
     * The popup the user is interacting with is NOT affected.
     */
    private fun silentlyFixDurationFromCallLog(
        context:   Context,
        prefs:     android.content.SharedPreferences,
        actualEnd: Long
    ) {
        val phone     = prefs.getString("call_phone", "") ?: return
        val startTime = prefs.getLong("call_start_time", 0L)
        if (phone.isBlank() || startTime == 0L) return

        val realDuration = getCallLogDuration(context, phone, startTime, actualEnd) ?: return
        if (realDuration <= 0L) return

        val cleanPhone = phone.filter { it.isDigit() }
        try {
            val dao = AppDatabase.getInstance(context).callRecordDao()
            // Only update if DB still has 0 or shorter duration (don't overwrite employee's status)
            val existing = kotlinx.coroutines.runBlocking { dao.getByPhoneAndTime(cleanPhone, startTime) }
            if (existing != null && existing.duration < realDuration) {
                kotlinx.coroutines.runBlocking {
                    dao.updateDurationAndStatus(cleanPhone, startTime, realDuration, existing.status)
                }
                Log.d(TAG, "Silent fix: duration corrected ${existing.duration}s → ${realDuration}s for $phone")
                try {
                    val name = prefs.getString("call_name", "") ?: ""
                    kotlinx.coroutines.runBlocking {
                        FirestoreSource.saveCallRecord(
                            CallRecord(phone = phone, name = name,
                                duration = realDuration, calledAt = startTime,
                                status = existing.status)
                        )
                    }
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "silentlyFixDuration error: ${e.message}")
        }
    }

    /**
     * Reads the call duration directly from Android CallLog — the most accurate source.
     * The OS telephony layer counts duration from actual connection (not from dial time),
     * so this matches exactly what the phone dialer displays.
     *
     * Matches by last 10 digits to handle +91 prefix differences.
     * Searches calls that started within 30 minutes of [startTime].
     * Returns null if no matching call is found in the log yet.
     */
    private fun getCallLogDuration(
        context:   Context,
        phone:     String,
        startTime: Long,
        actualEnd: Long
    ): Long? {
        if (phone.isBlank()) return null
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
                // Search calls within ±30 min of our start time
                "${android.provider.CallLog.Calls.DATE} > ? AND ${android.provider.CallLog.Calls.DATE} <= ?",
                arrayOf(
                    (startTime - 30_000L).toString(),
                    (actualEnd + 5_000L).toString()
                ),
                "${android.provider.CallLog.Calls.DATE} DESC LIMIT 10"
            )
            var result: Long? = null
            cursor?.use {
                while (it.moveToNext()) {
                    val numIdx  = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                    val durIdx  = it.getColumnIndex(android.provider.CallLog.Calls.DURATION)
                    val typeIdx = it.getColumnIndex(android.provider.CallLog.Calls.TYPE)
                    if (numIdx < 0 || durIdx < 0 || typeIdx < 0) continue
                    val logNum   = (it.getString(numIdx) ?: "").filter { c -> c.isDigit() }.takeLast(10)
                    val dur      = it.getLong(durIdx)
                    val callType = it.getInt(typeIdx)
                    val isOut    = callType == android.provider.CallLog.Calls.OUTGOING_TYPE
                    val isIn     = callType == android.provider.CallLog.Calls.INCOMING_TYPE
                    if (!isOut && !isIn) continue
                    if (logNum != cleanPhone) continue
                    result = dur   // may be 0 if OS hasn't written yet — caller checks
                    break
                }
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "getCallLogDuration error: ${e.message}")
            null
        }
    }

    private fun checkIncomingCallLogAndShowPopup(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            kotlinx.coroutines.delay(800)
            try {
                val resolver = context.contentResolver
                val cursor = resolver.query(
                    android.provider.CallLog.Calls.CONTENT_URI,
                    arrayOf(
                        android.provider.CallLog.Calls.NUMBER,
                        android.provider.CallLog.Calls.DURATION,
                        android.provider.CallLog.Calls.DATE,
                        android.provider.CallLog.Calls.TYPE
                    ),
                    null, null,
                    "${android.provider.CallLog.Calls.DATE} DESC LIMIT 1"
                )
                cursor?.use {
                    if (it.moveToFirst()) {
                        val numberIdx = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                        val durationIdx = it.getColumnIndex(android.provider.CallLog.Calls.DURATION)
                        val dateIdx = it.getColumnIndex(android.provider.CallLog.Calls.DATE)
                        val typeIdx = it.getColumnIndex(android.provider.CallLog.Calls.TYPE)

                        if (numberIdx >= 0 && durationIdx >= 0 && dateIdx >= 0 && typeIdx >= 0) {
                            val number = it.getString(numberIdx) ?: ""
                            val duration = it.getLong(durationIdx)
                            val timestamp = it.getLong(dateIdx)
                            val callType = it.getInt(typeIdx)

                            val now = System.currentTimeMillis()
                            val callEndTime = timestamp + (duration * 1000L)
                            if (callType == android.provider.CallLog.Calls.INCOMING_TYPE && duration > 0L && Math.abs(now - callEndTime) < 20000L) {
                                if (timestamp <= incomingPopupShownForTimestamp) return@launch
                                val cleanNum = number.filter { c -> c.isDigit() }
                                if (cleanNum.length >= 10) {
                                    val db = AppDatabase.getInstance(context)
                                    val lead = db.leadDao().getAllOnce().firstOrNull { l ->
                                        val stored = l.phone.filter { c -> c.isDigit() }
                                        stored.takeLast(10) == cleanNum.takeLast(10)
                                    }
                                    if (lead != null) {
                                        incomingPopupShownForTimestamp = timestamp
                                        Log.d(TAG, "Incoming lead call ended: ${lead.name} | ${duration}s")
                                        val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
                                        val calledAtStr = timeFmt.format(Date(timestamp))

                                        val record = CallRecord(
                                            phone = lead.phone,
                                            name = lead.name,
                                            duration = duration,
                                            calledAt = timestamp,
                                            status = "Pending"
                                        )

                                        withContext(Dispatchers.Main) {
                                            CallPopupNotifier.show(context, record, calledAtStr)
                                            Log.d(TAG, "CallPopupNotifier.show() fired for incoming: ${lead.name}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "checkIncomingCallLogAndShowPopup error: ${e.message}")
            }
        }
    }
}
