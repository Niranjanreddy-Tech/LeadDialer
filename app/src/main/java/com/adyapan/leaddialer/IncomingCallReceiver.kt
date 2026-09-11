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
        @Suppress("DEPRECATION")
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
                        // Number available directly — normal path
                        handleIncomingCall(context, incomingNumber)
                    } else if (incomingNumber.isBlank()) {
                        // Android 13+ fix: EXTRA_INCOMING_NUMBER is restricted/empty on API 33+
                        // when READ_CALL_LOG is denied or telephony withholds it.
                        // Fallback: wait 800ms for CallLog entry to appear, then read number from there.
                        Log.d(TAG, "RINGING: EXTRA_INCOMING_NUMBER empty — Android 13+ fallback via CallLog")
                        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
                            kotlinx.coroutines.delay(800L)
                            // Guard: only proceed if call is still active (not already ended/rejected)
                            val stillRinging = context
                                .getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
                                .getBoolean("was_ringing", false)
                            val alreadyOffhook = context
                                .getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
                                .getBoolean("was_offhook", false)
                            if (!stillRinging && !alreadyOffhook) {
                                Log.d(TAG, "Android 13+ fallback: call ended before 800ms — skipping")
                                return@launch
                            }
                            val currentSavedPhone = context
                                .getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
                                .getString("call_phone", "") ?: ""
                            val numberFromLog = getLatestIncomingNumberFromCallLog(context)
                            if (numberFromLog.isNotBlank() && currentSavedPhone != numberFromLog) {
                                Log.d(TAG, "Android 13+ fallback: got number from CallLog → $numberFromLog")
                                handleIncomingCall(context, numberFromLog)
                            } else {
                                Log.d(TAG, "Android 13+ fallback: no matching CallLog entry found")
                            }
                        }
                    }
                } else {
                    Log.d(TAG, "RINGING ignored for lead lookup — this is our outgoing call")
                }
            }

            TelephonyManager.CALL_STATE_OFFHOOK -> {
                wasOffhook = true
                prefs.edit().putBoolean("was_offhook", true).apply()

                val callPhone = prefs.getString("call_phone", "") ?: ""
                if (callPhone.isNotBlank()) {
                    CallAudioRecorder.startRecording(context, callPhone)
                }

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
                CallAudioRecorder.stopRecording()

                if (wasOffhook) {
                    val connected = prefs.getBoolean(CallManager.KEY_CONNECTED, false)

                    if (connected) {
                        // Our outgoing call ended — write actual end time
                        val actualEnd = System.currentTimeMillis()
                        val savedPhone     = prefs.getString("call_phone", "") ?: ""
                        val savedStartTime = prefs.getLong("call_start_time", 0L)
                        val savedName      = prefs.getString("call_name", "") ?: ""
                        val savedOffhook   = prefs.getLong(CallManager.KEY_OFFHOOK_TIME, 0L)
                        val isIncomingCall = prefs.getBoolean("is_incoming_call", false)

                        prefs.edit()
                            .putLong(CallManager.KEY_ACTUAL_END, actualEnd)
                            .putBoolean(CallManager.KEY_CONNECTED, false)
                            // Preserve phone/startTime for silentlyFix after IDLE clears them
                            .putString("last_call_phone", savedPhone)
                            .putLong("last_call_start", savedStartTime)
                            .putString("last_call_name", savedName)
                            .apply()
                        Log.d(TAG, "Outgoing call ended → KEY_ACTUAL_END written, launching popup")

                        // Step 1: Show popup IMMEDIATELY (no delay)
                        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
                            launchCallPopup(
                                context = context,
                                phone = savedPhone,
                                name = savedName,
                                startTime = savedStartTime,
                                offhookTime = savedOffhook,
                                isIncoming = isIncomingCall,
                                actualEnd = actualEnd
                            )
                        }

                        // Step 2a: After 3s — first attempt (OS usually writes CallLog within 1-3s)
                        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
                            kotlinx.coroutines.delay(3000L)
                            silentlyFixDurationFromCallLog(context, prefs, actualEnd)
                        }

                        // Step 2b: After 10s — guaranteed fallback attempt
                        // Even if user dismissed popup or 3s attempt got 0, OS always writes by 10s
                        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
                            kotlinx.coroutines.delay(10_000L)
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
                        val savedStartTime = prefs.getLong("call_start_time", 0L)
                        val savedName      = prefs.getString("call_name", "") ?: ""
                        val savedOffhook   = prefs.getLong(CallManager.KEY_OFFHOOK_TIME, 0L)

                        if (isIncomingLead && savedPhone.isNotBlank()) {
                            // Incoming lead call — launch popup using saved lead prefs
                            val actualEnd = System.currentTimeMillis()
                            prefs.edit()
                                .putLong(CallManager.KEY_ACTUAL_END, actualEnd)
                                .putBoolean(CallManager.KEY_CONNECTED, false)
                                .apply()
                            Log.d(TAG, "IDLE: incoming lead (race-condition path) → launchCallPopup from prefs")
                            LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
                                launchCallPopup(
                                    context = context,
                                    phone = savedPhone,
                                    name = savedName,
                                    startTime = savedStartTime,
                                    offhookTime = savedOffhook,
                                    isIncoming = isIncomingLead,
                                    actualEnd = actualEnd
                                )
                            }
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

        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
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


    private fun launchCallPopup(
        context: Context,
        phone: String,
        name: String,
        startTime: Long,
        offhookTime: Long,
        isIncoming: Boolean,
        actualEnd: Long
    ) {
        val connectedMs = if (offhookTime > 0L) actualEnd - offhookTime
                          else actualEnd - startTime
 
        val prefs = context.getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)

        if (!isIncoming && connectedMs < 1000L) {
            Log.d(TAG, "Connected duration ${connectedMs}ms < 1s — dual-SIM false trigger, resetting timings only")
            prefs.edit()
                .putLong(CallManager.KEY_ACTUAL_END, 0L)
                .putLong(CallManager.KEY_OFFHOOK_TIME, 0L)
                .putBoolean(CallManager.KEY_CONNECTED, false)
                .apply()
 
            if (phone.isNotBlank()) {
                val callStartTime = startTime
                LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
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
 
 
        val callLogDuration = getCallLogDuration(context, phone, startTime, actualEnd)
        val duration = when {
            callLogDuration != null && callLogDuration > 0 -> {
                // Call was answered — use exact OS-measured talk time
                Log.d(TAG, "Duration from CallLog: ${callLogDuration}s (ring calc was ${connectedMs/1000}s)")
                callLogDuration
            }
            callLogDuration != null && callLogDuration == 0L -> {
 
                Log.d(TAG, "CallLog duration=0 → call not answered, setting 0 (ring was ${connectedMs/1000}s)")
                0L
            }
            else -> {
                Log.d(TAG, "No CallLog entry found — fallback calc: ${connectedMs/1000}s")
                (connectedMs / 1000).coerceAtLeast(0L)
            }
        }
 
 
        val autoStatus = if (duration == 0L) "Not Connected" else "Pending"
 
        val calledAt    = if (startTime > 0L) startTime else actualEnd - (duration * 1000)
        val timeFmt     = SimpleDateFormat("hh:mm a", Locale.getDefault())
        val calledAtStr = timeFmt.format(Date(calledAt))
 
        val cleanPhone = phone.filter { it.isDigit() }
        val cleanLast10 = cleanPhone.takeLast(10)
 
        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getInstance(context)
 
                // Resolve real lead name or phone number immediately (don't default to "Manual Dial")
                val foundLead = CallManager.currentLead
                    ?: db.leadDao().getAllOnce().firstOrNull { l ->
                        l.phone.filter { it.isDigit() }.takeLast(10) == cleanLast10
                    }
 
                val resolvedName = when {
                    foundLead != null && foundLead.name.isNotBlank() && foundLead.name != "Manual Dial" -> foundLead.name
                    name.isNotBlank() && name != "Manual Dial" -> name
                    else -> phone.ifBlank { "Manual Dial" }
                }
 
                Log.d(TAG, "Call ended: name=$resolvedName phone=$cleanPhone duration=${duration}s status=$autoStatus calledAt=$calledAtStr")
 
                val record = CallRecord(
                    phone     = cleanPhone,
                    name      = resolvedName,
                    duration  = duration,
                    calledAt  = calledAt,
                    status    = autoStatus
                )
 
                val dao = db.callRecordDao()
                val existing = dao.getByPhoneAndTime(cleanPhone, calledAt)
                val finalRecord = if (existing != null) {
                    val newStatus = if (existing.status == "Dialed" || existing.status == "Not Connected" || existing.status == "Pending")
                        autoStatus else existing.status
                    val updated = existing.copy(
                        duration = if (duration > 0L) duration else existing.duration,
                        status   = newStatus
                    )
                    dao.update(updated)
                    Log.d(TAG, "AUTO-LOG: existing record UPDATED by ID duration=${duration}s status=$newStatus for $resolvedName ✅")
                    updated
                } else {
                    dao.insert(record)
                    Log.d(TAG, "AUTO-LOG: fresh record INSERTED for $resolvedName ($cleanPhone) — no preliminary existed ✅")
                    CallDurationHealWorker.schedule(context, cleanPhone, resolvedName, calledAt)
                    record
                }
 
                try {
                    FirestoreSource.saveCallRecord(finalRecord)
                } catch (fe: Exception) {
                    Log.w(TAG, "AUTO-LOG: Firestore push failed (offline queue will retry): ${fe.message}")
                }
 
                val isHR = prefs.getBoolean("is_hr_user", false) || FirestoreSource.isHR
 
                if (isHR) {
                    // HR calls: Auto-save directly without popup!
                    val hrStatus = if (duration > 0L) "Connected" else "Not Connected"
                    val hrRecord = finalRecord.copy(status = hrStatus)
                    dao.update(hrRecord)
                    try {
                        FirestoreSource.saveCallRecord(hrRecord)
                    } catch (fe: Exception) {
                        Log.w(TAG, "HR Auto-log push failed: ${fe.message}")
                    }
                    Log.d(TAG, "HR call ended: Auto-saved without popup! status=$hrStatus duration=${duration}s ✅")
                } else if (duration > 0L) {
                    CallPopupNotifier.show(context, finalRecord, calledAtStr)
                    Log.d(TAG, "Popup fired for ${finalRecord.name} | ${finalRecord.duration}s ✅")
                } else {
                    Log.d(TAG, "Unanswered call — silently logged as Not Connected, no popup ✅")
                }
 
            } catch (e: Exception) {
                Log.e(TAG, "AUTO-LOG: DB save failed: ${e.message}")
            }
        }
    }


    private fun silentlyFixDurationFromCallLog(
        context:   Context,
        prefs:     android.content.SharedPreferences,
        actualEnd: Long
    ) {
        // Use preserved keys — regular call_phone is cleared by IDLE state handler
        val phone     = prefs.getString("last_call_phone", null)
                     ?: prefs.getString("call_phone", "") ?: ""
        val startTime = prefs.getLong("last_call_start", 0L)
                     .takeIf { it > 0L } ?: prefs.getLong("call_start_time", 0L)
        val name      = prefs.getString("last_call_name", null)
                     ?: prefs.getString("call_name", "") ?: ""
        if (phone.isBlank() || startTime == 0L) return

        val realDuration = getCallLogDuration(context, phone, startTime, actualEnd) ?: return
        // Only proceed if we got a real duration from CallLog
        if (realDuration <= 0L) return

        val cleanPhone = phone.filter { it.isDigit() }

        // Fully async — NEVER blocks any thread
        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
            try {
                val dao      = AppDatabase.getInstance(context).callRecordDao()
                val existing = dao.getByPhoneAndTime(cleanPhone, startTime)

                if (existing != null && existing.duration < realDuration) {
                    // Update: real duration is more than what we have (includes 0→real fix)
                    val newStatus = when {
                        existing.status == "Not Connected" || existing.status == "Pending"
                            || existing.status == "Dialed" -> "Pending" // was unanswered, now answered
                        else -> existing.status // keep user-selected status (Connected, Interested, etc.)
                    }
                    dao.updateDurationAndStatus(cleanPhone, startTime, realDuration, newStatus)
                    Log.d(TAG, "Silent fix: ${existing.duration}s → ${realDuration}s status=$newStatus for $phone ✅")

                    try {
                        FirestoreSource.saveCallRecord(
                            CallRecord(phone = phone, name = name,
                                duration = realDuration, calledAt = startTime,
                                status   = newStatus)
                        )
                    } catch (_: Exception) {}
                } else if (existing == null) {
                    // No record at all — insert fresh with real duration
                    Log.d(TAG, "Silent fix: no existing record, inserting ${realDuration}s for $phone ✅")
                    dao.insert(CallRecord(phone = cleanPhone, name = name,
                        duration = realDuration, calledAt = startTime, status = "Pending"))
                    try {
                        FirestoreSource.saveCallRecord(
                            CallRecord(phone = phone, name = name,
                                duration = realDuration, calledAt = startTime,
                                status   = "Pending")
                        )
                    } catch (_: Exception) {}
                } else {
                    Log.d(TAG, "Silent fix: existing ${existing.duration}s >= callLog ${realDuration}s — no update needed")
                }
            } catch (e: Exception) {
                Log.w(TAG, "silentlyFixDuration error: ${e.message}")
            }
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
        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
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

    /**
     * Android 13+ fallback: reads the most recent INCOMING call from CallLog
     * that appeared within the last 10 seconds.
     *
     * Used when EXTRA_INCOMING_NUMBER is empty (restricted on API 33+ without READ_CALL_LOG).
     * CallLog entry appears within ~0.5–1s after ringing starts on most devices.
     *
     * Returns empty string if no matching entry found.
     */
    private fun getLatestIncomingNumberFromCallLog(context: Context): String {
        return try {
            val since = System.currentTimeMillis() - 10_000L  // within last 10 seconds
            val cursor = context.contentResolver.query(
                android.provider.CallLog.Calls.CONTENT_URI,
                arrayOf(
                    android.provider.CallLog.Calls.NUMBER,
                    android.provider.CallLog.Calls.DATE,
                    android.provider.CallLog.Calls.TYPE
                ),
                "${android.provider.CallLog.Calls.TYPE} = ? AND ${android.provider.CallLog.Calls.DATE} > ?",
                arrayOf(
                    android.provider.CallLog.Calls.INCOMING_TYPE.toString(),
                    since.toString()
                ),
                "${android.provider.CallLog.Calls.DATE} DESC"
            )
            var result = ""
            cursor?.use {
                if (it.moveToFirst()) {
                    val numIdx = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                    if (numIdx >= 0) result = it.getString(numIdx) ?: ""
                }
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "getLatestIncomingNumberFromCallLog error: ${e.message}")
            ""
        }
    }
}
