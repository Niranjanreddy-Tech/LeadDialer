package com.adyapan.leaddialer

import android.app.*
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.CallLog
import android.util.Log
import androidx.core.app.NotificationCompat
import android.content.pm.ServiceInfo
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BULLETPROOF 3-LAYER CALL DETECTION — popup NEVER misses.
 *
 * MEMORY LEAK FIXES (v2):
 *  - ContentObserver.onChange() now uses debounce instead of launching a new
 *    coroutine on every single call-log change. Previously this caused thousands
 *    of leaked coroutines after 2+ hours of use → OOM crash.
 *  - isCheckRunning AtomicBoolean prevents concurrent checkAndShowPopup executions.
 *  - serviceScope uses SupervisorJob so one child failure doesn't kill the rest.
 */
class CallMonitorService : Service() {

    private var isMonitoring = false
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var callLogObserver: ContentObserver? = null

    // When true (HR mode): record calls to Firebase silently — no popup shown
    @Volatile private var silentMode = false

    // Duplicate popup guard — tracks CallLog DATE of last popup shown
    @Volatile private var popupShownForTimestamp = 0L

    // When callActive went false — triggers aggressive polling window
    @Volatile private var callEndedAt = 0L

    // ── Debounce for ContentObserver ──────────────────────────────────────────
    // Prevents launching a new coroutine on every rapid-fire onChange event.
    // Instead, waits 300ms after the last event before executing the check.
    private var debounceJob: Job? = null

    // ── Concurrency guard ─────────────────────────────────────────────────────
    // Ensures only ONE checkAndShowPopup runs at a time (no duplicate DB queries)
    private val isCheckRunning = AtomicBoolean(false)

    companion object {
        private const val TAG = "CallMonitorService"
        private const val NOTIFICATION_ID = 9876
        private const val CHANNEL_ID = "call_monitor_channel"
        const val EXTRA_SILENT_MODE = "silent_mode"

        /** Start in normal mode (employee) — shows popup after each call. */
        fun start(context: Context) {
            try {
                val intent = Intent(context, CallMonitorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException on Android 12+
                // when app is in background. Safe to ignore — service will
                // be started next time user opens the app.
                android.util.Log.w(TAG, "Could not start CallMonitorService (app in bg): ${e.message}")
            }
        }

        /** Start in silent mode (HR) — records calls to Firebase WITHOUT showing popup. */
        fun startSilent(context: Context) {
            try {
                val intent = Intent(context, CallMonitorService::class.java)
                    .putExtra(EXTRA_SILENT_MODE, true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                android.util.Log.w(TAG, "Could not start CallMonitorService silent (app in bg): ${e.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallMonitorService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        // CRITICAL: createNotificationChannel + startForeground must be called
        // as the VERY FIRST thing in onCreate to avoid ForegroundServiceDidNotStartInTimeException
        createNotificationChannel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    createNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    createNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, createNotification())
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed: ${e.message}")
            stopSelf()
            return
        }
        startMonitoring()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Latch silent mode from the starting Intent (HR mode = no popup)
        if (intent?.getBooleanExtra(EXTRA_SILENT_MODE, false) == true) {
            silentMode = true
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Call Monitoring",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitoring calls in background"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Lead Dialer Active")
            .setContentText("Monitoring calls...")
            .setSmallIcon(R.drawable.ic_phone)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true

        // ── LAYER 2: CallLog ContentObserver ─────────────────────────────────
        // FIX: Instead of launching a new coroutine on EVERY onChange, we cancel
        // the previous debounce job and wait 300ms. This prevents thousands of
        // coroutines from accumulating over hours of use.
        callLogObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                debounceJob?.cancel()
                debounceJob = serviceScope.launch {
                    delay(300) // debounce: wait 300ms for rapid-fire events to settle
                    checkAndShowPopup(source = "ContentObserver")
                }
            }
        }
        try {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, callLogObserver!!)
        } catch (e: SecurityException) {
            // READ_CALL_LOG permission not granted — service still runs, just without ContentObserver layer
            Log.w(TAG, "READ_CALL_LOG not granted, ContentObserver skipped: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "ContentObserver register failed: ${e.message}")
        }

        // ── LAYER 3: Edge-detect callActive flag going false ─────────────────
        serviceScope.launch {
            var prevActive = false
            while (isMonitoring) {
                val nowActive = CallManager.callActive
                if (prevActive && !nowActive) {
                    callEndedAt = System.currentTimeMillis()
                    Log.d(TAG, "callActive → false detected, starting aggressive window")
                    checkAndShowPopup(source = "EdgeDetect-Immediate")
                }
                prevActive = nowActive
                delay(2000) // 2s is sufficient for edge detection; 500ms was wasteful
            }
        }

        // ── LAYER 3b: Polling after call ends ─────────────────────────────────
        // Polls every 2 seconds for 60 seconds after call ends.
        serviceScope.launch {
            while (isMonitoring) {
                val ended = callEndedAt
                val now   = System.currentTimeMillis()

                if (ended > 0L && now - ended < 60_000L) {
                    checkAndShowPopup(source = "Polling-2s")
                    delay(2000)
                } else {
                    if (ended > 0L && now - ended >= 60_000L) {
                        callEndedAt = 0L
                        Log.d(TAG, "Aggressive polling window expired")
                    }
                    delay(5000) // Idle: check every 5s (was 3s, reduced load)
                }
            }
        }

        Log.d(TAG, "3-layer monitoring started — memory-safe version")
    }

    /**
     * Core popup logic. Guarded by AtomicBoolean to ensure only ONE execution
     * at a time — prevents duplicate DB queries from concurrent coroutines.
     */
    private suspend fun checkAndShowPopup(source: String) {
        // Skip if another check is already running — prevents duplicate work
        if (!isCheckRunning.compareAndSet(false, true)) return

        try {
            val prefs     = getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
            val isPending = prefs.getBoolean(CallManager.KEY_PENDING, false)

            if (!CallManager.callActive && !isPending && callEndedAt == 0L) return

            val cursor = contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.DURATION,
                    CallLog.Calls.DATE,
                    CallLog.Calls.TYPE
                ),
                null, null,
                "${CallLog.Calls.DATE} DESC LIMIT 1"
            ) ?: return

            cursor.use {
                if (!it.moveToFirst()) return

                val numberIdx   = it.getColumnIndex(CallLog.Calls.NUMBER)
                val durationIdx = it.getColumnIndex(CallLog.Calls.DURATION)
                val dateIdx     = it.getColumnIndex(CallLog.Calls.DATE)
                val typeIdx     = it.getColumnIndex(CallLog.Calls.TYPE)

                if (numberIdx < 0 || durationIdx < 0 || dateIdx < 0 || typeIdx < 0) return

                val number    = it.getString(numberIdx) ?: ""
                val duration  = it.getLong(durationIdx)
                val timestamp = it.getLong(dateIdx)
                val callType  = it.getInt(typeIdx)

                // Accept both OUTGOING (manual dial) and INCOMING (lead called us)
                val isOutgoing = callType == CallLog.Calls.OUTGOING_TYPE
                val isIncoming = callType == CallLog.Calls.INCOMING_TYPE
                if (!isOutgoing && !isIncoming) return
                // ── Duration=0 race condition fix ──────────────────────────────────
                // CallLog duration can be 0 right after call ends (OS hasn't written
                // final duration yet). Instead of skipping popup, calculate duration
                // from our own callStartTime stored in SharedPrefs.
                var finalDuration = duration
                if (finalDuration <= 0L && callEndedAt > 0L) {
                    val prefs2   = getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
                    val startMs  = prefs2.getLong("call_start_time", 0L)
                    val offhookMs = prefs2.getLong(CallManager.KEY_OFFHOOK_TIME, 0L)
                    val referenceMs = if (offhookMs > 0L) offhookMs else startMs
                    if (referenceMs > 0L) {
                        finalDuration = ((callEndedAt - referenceMs) / 1000L).coerceAtLeast(1L)
                        Log.d(TAG, "[$source] duration=0 from CallLog — using prefs fallback: ${finalDuration}s")
                    }
                }
                if (finalDuration <= 0L) return  // genuinely 0 (missed/rejected) — skip
                if (timestamp <= popupShownForTimestamp) return

                // For incoming calls, also check if it was flagged as an incoming lead call
                val isIncomingLead = prefs.getBoolean("is_incoming_call", false)
                if (isIncoming && !isIncomingLead) return  // ignore non-lead incoming calls

                // Always match call log using the fresh phone stored in preferences
                val savedPhone = prefs.getString("call_phone", "") ?: ""
                val savedName  = prefs.getString("call_name",  "") ?: ""
                if (savedPhone.isBlank()) return

                val cleanCallLogNum = number.filter { c -> c.isDigit() }
                val cleanLeadPhone  = savedPhone.filter { c -> c.isDigit() }.takeLast(10)

                if (cleanLeadPhone.isBlank() || !cleanCallLogNum.endsWith(cleanLeadPhone)) return

                val db = AppDatabase.getInstance(applicationContext)
                val foundLead = CallManager.currentLead
                    ?: db.leadDao().getAllOnce().firstOrNull { l ->
                        l.phone.filter { it.isDigit() }.takeLast(10) == cleanLeadPhone
                    }

                val resolvedPhone = savedPhone.ifBlank { number }
                val resolvedName  = when {
                    foundLead != null && foundLead.name.isNotBlank() && foundLead.name != "Manual Dial" -> foundLead.name
                    savedName.isNotBlank() && savedName != "Manual Dial" -> savedName
                    else -> resolvedPhone
                }

                val lead = foundLead ?: Lead(name = resolvedName, phone = resolvedPhone)

                // Atomic duplicate guard
                synchronized(this@CallMonitorService) {
                    if (timestamp <= popupShownForTimestamp) return
                    popupShownForTimestamp = timestamp
                }

                CallManager.callActive = false
                callEndedAt = 0L

                val record = CallRecord(
                    phone    = resolvedPhone,
                    name     = resolvedName,
                    duration = finalDuration,
                    calledAt = timestamp,
                    status   = "Pending"
                )

                Log.d(TAG, "[$source] Call recorded: ${lead.name} | ${finalDuration}s | silent=$silentMode")

                if (silentMode) {
                    // ── HR Silent Mode: save to Firebase directly, skip popup ──────
                    val db2 = AppDatabase.getInstance(applicationContext)
                    LeadDialerApp.applicationScope.launch {
                        try {
                            // ── DUPLICATE FIX: Check if "Manual Dial" record already exists ──
                            // When user dials manually, IncomingCallReceiver saves a preliminary
                            // "Manual Dial" record. CallMonitorService then fires again with the
                            // real phone — creating 2 entries. We UPDATE the existing one instead.
                            val existing = db2.callRecordDao().getByPhoneAndTime(resolvedPhone, timestamp)
                            if (existing != null && (existing.name == "Manual Dial" || existing.name.isBlank())) {
                                db2.callRecordDao().updateDurationAndStatus(resolvedPhone, timestamp, finalDuration, "Pending")
                                Log.d(TAG, "[$source] Updated existing Manual Dial record (no duplicate)")
                            } else {
                                db2.callRecordDao().insert(record)
                            }
                            FirestoreSource.saveCallRecord(record)
                            Log.d(TAG, "[$source] Silent record saved to Firebase (HR)")
                        } catch (e: Exception) {
                            Log.e(TAG, "[$source] Silent save error: ${e.message}")
                        }
                    }
                } else {
                    // ── Employee Mode: fire popup as usual ────────────────────────
                    val db3 = AppDatabase.getInstance(applicationContext)
                    val existing = db3.callRecordDao().getByPhoneAndTime(resolvedPhone, timestamp)
                    if (existing != null && (existing.name == "Manual Dial" || existing.name.isBlank())) {
                        db3.callRecordDao().updateDurationAndStatus(resolvedPhone, timestamp, finalDuration, "Pending")
                        Log.d(TAG, "[$source] Updated existing Manual Dial record before popup (no duplicate)")
                    }

                    // ── FIX: Push "Pending" to Firebase using CANONICAL calledAt ──
                    // CRITICAL: Use Room DB's calledAt (not call log timestamp) so that
                    // the popup's later status update hits the SAME Firebase node.
                    // Mismatch was causing 2 nodes: one "Pending" (never updated) + one "Connected"
                    serviceScope.launch {
                        try {
                            // Re-fetch canonical timestamp from Room DB after any updates above
                            val canonicalRecord = db3.callRecordDao().getByPhoneAndTime(resolvedPhone, timestamp)
                            val syncRecord = if (canonicalRecord != null) {
                                // Use canonical calledAt from Room DB — this matches what popup will use
                                record.copy(calledAt = canonicalRecord.calledAt, name = canonicalRecord.name.takeIf { it.isNotBlank() } ?: record.name)
                            } else {
                                record
                            }
                            FirestoreSource.saveCallRecord(syncRecord)
                            Log.d(TAG, "[$source] Auto-synced Pending call (calledAt=${syncRecord.calledAt}) → admin can see it")
                        } catch (e: Exception) {
                            Log.w(TAG, "[$source] Auto-sync to Firebase failed (non-fatal): ${e.message}")
                        }
                    }

                    // Pass canonical record to popup so it uses matching calledAt
                    val popupRecord = run {
                        val canonical = db3.callRecordDao().getByPhoneAndTime(resolvedPhone, timestamp)
                        if (canonical != null) record.copy(calledAt = canonical.calledAt) else record
                    }
                    withContext(Dispatchers.Main) {
                        CallPopupNotifier.show(this@CallMonitorService, popupRecord, "")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "[$source] checkAndShowPopup error: ${e.message}")
        } finally {
            // CRITICAL: Always release the lock, even on exception
            isCheckRunning.set(false)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isMonitoring = false
        debounceJob?.cancel()
        callLogObserver?.let { contentResolver.unregisterContentObserver(it) }
        serviceScope.cancel()
        Log.d(TAG, "Monitoring stopped — all coroutines cancelled")
    }
}