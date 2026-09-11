package com.adyapan.leaddialer

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private const val TAG_CALL_VM   = "CallViewModel"
/** Sync every 40 calls during day. After 7:50 PM → sync on every single call. */
private const val BATCH_SYNC_THRESHOLD = 40

class CallViewModel(application: Application) : AndroidViewModel(application) {

    private val repo    = CallRepository.create(application)
    private val leadDao = AppDatabase.getInstance(application).leadDao()

    val allRecords: LiveData<List<CallRecord>> = repo.allRecords.asLiveData()

    // Shown in UI so employee knows how many calls until next sync
    private val _callsUntilSync = MutableLiveData(BATCH_SYNC_THRESHOLD)
    val callsUntilSync: LiveData<Int> = _callsUntilSync

    private val _lastSyncedAt = MutableLiveData(0L)
    val lastSyncedAt: LiveData<Long> = _lastSyncedAt

    /** Returns true if current time is 8:00 PM or later (end-of-day mode). */
    private fun isAfterEvening(): Boolean {
        val cal  = java.util.Calendar.getInstance()
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val min  = cal.get(java.util.Calendar.MINUTE)
        return hour > 20 || (hour == 20 && min >= 0)  // 20:00 = 8:00 PM
    }

    /**
     * Working hours: 11:15 AM (11:15) to 8:00 PM (20:00).
     * Before 11:15 AM — employees haven't started, no Firebase writes needed.
     * After  8:00 PM  — isAfterEvening() handles (every-call sync).
     */
    private fun isWorkingHours(): Boolean {
        val cal  = java.util.Calendar.getInstance()
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val min  = cal.get(java.util.Calendar.MINUTE)
        val afterStart = hour > 11 || (hour == 11 && min >= 15)  // 11:15 AM
        val beforeEnd  = hour < 20                                // before 8 PM
        return afterStart && beforeEnd
    }

    init {
        repo.startRealtimeSync(viewModelScope)  // no-op, kept for compatibility
    }

    override fun onCleared() {
        super.onCleared()
        repo.stopRealtimeSync()
    }

    /**
     * Save a call record to Room DB immediately (instant, offline-first)
     * and trigger an immediate real-time sync to Firebase and Sheets.
     *
     * Flow:
     *  Step A — Single record pushed to RTDB instantly (~100ms) → Admin sees it LIVE.
     *  Step B — Full batch sync runs in background (leads + all records + Sheets).
     *
     * UPSERT logic:
     *  1. Try UPDATE first — this updates the auto-logged "Dialed" record with real status.
     *  2. If no existing record (edge case: no auto-log), INSERT as new.
     *  Phone is always cleaned to digits so it matches the auto-log exactly.
     */
    fun saveRecord(record: CallRecord) {
        LeadDialerApp.applicationScope.launch(Dispatchers.IO) {
            // Clean phone to digits — must match the auto-log record saved in saveCallPrefs
            val cleanPhone  = record.phone.filter { it.isDigit() }
            val cleanRecord = record.copy(phone = cleanPhone)

            // 1. Try UPDATE first if existing call record found within 5-minute window
            val dao = AppDatabase.getInstance(getApplication()).callRecordDao()
            val existingRecord = dao.getByPhoneAndTime(cleanPhone, cleanRecord.calledAt)
            
            // Enforce canonical timestamp (preliminary record's timestamp) to prevent duplicate nodes in Firebase
            val canonicalCalledAt = existingRecord?.calledAt ?: cleanRecord.calledAt
            val finalRecord = cleanRecord.copy(calledAt = canonicalCalledAt)

            if (existingRecord != null) {
                val updated = existingRecord.copy(
                    duration = if (finalRecord.duration > 0L) finalRecord.duration else existingRecord.duration,
                    status   = finalRecord.status,
                    note     = finalRecord.note.ifBlank { existingRecord.note },
                    aiSummary = finalRecord.aiSummary.ifBlank { existingRecord.aiSummary },
                    aiFullDetails = finalRecord.aiFullDetails.ifBlank { existingRecord.aiFullDetails }
                )
                dao.update(updated)
            } else {
                repo.insert(finalRecord)
            }

            // 3. Update lead status in Room
            val lead = leadDao.getByPhone(cleanPhone)
            val updatedLead = if (lead != null) {
                val ul = lead.copy(
                    status   = finalRecord.status,
                    calledAt = finalRecord.calledAt,
                    duration = finalRecord.duration.toInt()
                )
                leadDao.update(ul)
                ul
            } else {
                null
            }

            // ── STEP A: Push ONLY this one record & lead to RTDB instantly ────────────────
            // This triggers the admin's listeners within ~100-300ms.
            // Admin dashboard and call history update in real-time WITHOUT waiting for batch sync.
            try {
                val recordWithAi = if (finalRecord.aiSummary.isBlank()) {
                    val audioFile = CallAudioRecorder.getLatestRecording(getApplication(), finalRecord.phone)
                    val aiRes = GeminiCallSummarizer.generateSummary(finalRecord, audioFile, context = getApplication())
                    finalRecord.copy(
                        aiSummary = aiRes.aiSummary,
                        aiFullDetails = aiRes.aiFullDetails
                    )
                } else {
                    finalRecord
                }
                val pushed = FirestoreSource.saveCallRecord(recordWithAi)
                if (!pushed) {
                    // Quick retry after 3 seconds for transient network drops
                    kotlinx.coroutines.delay(3000L)
                    val retryPushed = FirestoreSource.saveCallRecord(recordWithAi)
                    Log.d(TAG_CALL_VM, "Retry push result: $retryPushed")
                } else {
                    Log.d(TAG_CALL_VM, "Instant push: single record with AI summary synced to RTDB → admin updated")
                }
            } catch (e: Exception) {
                Log.w(TAG_CALL_VM, "Instant single-record push failed (will auto-sync via safety net): ${e.message}")
            }

            if (updatedLead != null) {
                try {
                    FirestoreSource.saveLead(updatedLead)
                    Log.d(TAG_CALL_VM, "Instant push: lead counters & status updated in RTDB")
                } catch (e: Exception) {
                    Log.w(TAG_CALL_VM, "Instant lead push failed: ${e.message}")
                }
            }

            // 3. Update today's attendance call count automatically
            try {
                val dayStart = getTodayStartMs()
                val dayEnd = dayStart + 24 * 60 * 60 * 1000L
                val todayCount = repo.countTodayCalls(dayStart, dayEnd)
                
                val todayStr = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault()).format(java.util.Date(record.calledAt))
                val attendanceDao = AppDatabase.getInstance(getApplication()).attendanceDao()
                val existingAttend = attendanceDao.getByDate(todayStr)
                if (existingAttend != null) {
                    val updatedAttend = existingAttend.copy(totalCalls = todayCount)
                    attendanceDao.update(updatedAttend)
                    try {
                        FirestoreSource.saveAttendance(updatedAttend)
                    } catch (fe: Exception) {
                        Log.e(TAG_CALL_VM, "Failed to sync attendance to Firestore: ${fe.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG_CALL_VM, "Failed to update attendance call count: ${e.message}")
            }

            // COST FIX: Removed batchSyncNow() from here.
            // Previously ALL today's records were re-uploaded on every single call
            // (10 calls = 10 x 10 = 100 writes instead of 10).
            // Now only the single new record syncs instantly (Step A above).
            // Full batch sync runs when app goes to background (MainActivity.onStop).
            Log.d(TAG_CALL_VM, "Single record synced instantly. Batch sync deferred to onStop.")
        }
    }

    /** Pull call records from Firebase RTDB into Room — called once after login */
    fun syncCallRecordsFromFirebase() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dao = AppDatabase.getInstance(getApplication()).callRecordDao()

                // ── Auto-cleanup: keep only last 30 days in local Room DB ──────────
                // Prevents Room DB from growing indefinitely on low-storage devices.
                // RTDB is source of truth; Room is just a local cache.
                val cutoff30Days = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
                dao.deleteOlderThan(cutoff30Days)
                val remaining = dao.totalCount()
                Log.d(TAG_CALL_VM, "Room DB cleanup done — $remaining records kept (last 30 days)")

                val remoteRecords = FirestoreSource.fetchCallRecordsOnce()
                remoteRecords.forEach { record ->
                    repo.insert(record) // IGNORE strategy = no duplicates
                }
                Log.d(TAG_CALL_VM, "syncCallRecordsFromFirebase: ${remoteRecords.size} records loaded")
            } catch (e: Exception) {
                Log.e(TAG_CALL_VM, "syncCallRecordsFromFirebase error: ${e.message}")
            }
        }
    }

    /** Force a batch sync right now (e.g. at end of day or when sales marked) */
    fun forceSyncNow() {
        viewModelScope.launch(Dispatchers.IO) {
            batchSyncNow()
        }
    }

    private suspend fun batchSyncNow() {
        try {
            val allLeads   = leadDao.getAllOnce()
            val allRecords = repo.getAllOnce()

            // 1. Only push CALLED leads (calledAt > 0) to RTDB to save costs and prevent restoring deleted uncalled leads
            val calledLeads = allLeads.filter { it.calledAt > 0L }
            if (calledLeads.isNotEmpty()) {
                FirestoreSource.saveLeadsBatch(calledLeads)
                Log.d(TAG_CALL_VM, "Batch: ${calledLeads.size} called leads pushed to RTDB")
            }

            // 2. Only push TODAY'S call records to RTDB to avoid re-uploading entire history on every call
            val todayStart = getTodayStartMs()
            val todayRecords = allRecords.filter { it.calledAt >= todayStart }
            if (todayRecords.isNotEmpty()) {
                FirestoreSource.saveCallRecordsBatch(todayRecords)
                Log.d(TAG_CALL_VM, "Batch: ${todayRecords.size} today's call records pushed to RTDB")
            }

            // 3. Google Sheets sync (background, non-blocking) - kept full for sheet parity (free of cost)
            try {
                val notesMap = allLeads.associateBy({ it.phone }, { it.notes })
                SheetsSync.syncAllLeads(getApplication(), allLeads)
                SheetsSync.syncCallRecords(getApplication(), allRecords, notesMap)
            } catch (e: Exception) {
                Log.w(TAG_CALL_VM, "Sheets sync failed (non-fatal): ${e.message}")
            }

            _lastSyncedAt.postValue(System.currentTimeMillis())
            Log.d(TAG_CALL_VM, "Batch sync DONE — ${calledLeads.size} leads, ${todayRecords.size} today's calls synced to Firebase")
        } catch (e: Exception) {
            Log.e(TAG_CALL_VM, "batchSyncNow error: ${e.message}")
        }
    }

    private fun getTodayStartMs(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

class CallViewModelFactory(private val app: Application) :
    androidx.lifecycle.ViewModelProvider.Factory {
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return CallViewModel(app) as T
    }
}
