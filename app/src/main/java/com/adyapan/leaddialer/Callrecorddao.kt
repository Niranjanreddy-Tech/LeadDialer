package com.adyapan.leaddialer

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CallRecordDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: CallRecord)

    @Update
    suspend fun update(record: CallRecord)

    @Query("SELECT * FROM call_records ORDER BY calledAt DESC")
    fun getAll(): Flow<List<CallRecord>>

    @Query("SELECT * FROM call_records WHERE phone = :phone ORDER BY calledAt DESC LIMIT 1")
    suspend fun getLatestByPhone(phone: String): CallRecord?

    @Query("SELECT * FROM call_records WHERE (phone = :phone OR SUBSTR(phone, -10) = SUBSTR(:phone, -10)) AND calledAt >= :calledAtFrom AND calledAt <= :calledAtTo ORDER BY calledAt DESC LIMIT 1")
    suspend fun getByPhoneAndTime(phone: String, calledAtFrom: Long, calledAtTo: Long): CallRecord?

    @Query("SELECT COUNT(*) FROM call_records WHERE status = 'Connected'")
    suspend fun totalConnected(): Int

    @Query("DELETE FROM call_records")
    suspend fun deleteAll()

    @Query("SELECT * FROM call_records")
    suspend fun getAllOnce(): List<CallRecord>

    /** Returns today's records sorted oldest-first — used to compute inter-call gaps. */
    @Query("SELECT * FROM call_records WHERE calledAt >= :dayStart AND calledAt < :dayEnd ORDER BY calledAt ASC")
    suspend fun getTodaySortedAsc(dayStart: Long, dayEnd: Long): List<CallRecord>

    @Query("SELECT COUNT(*) FROM call_records WHERE calledAt >= :dayStart AND calledAt < :dayEnd")
    suspend fun countTodayCalls(dayStart: Long, dayEnd: Long): Int

    /** Returns all calls made on or after [since] timestamp — used for offline sync retry. */
    @Query("SELECT * FROM call_records WHERE calledAt >= :since ORDER BY calledAt ASC")
    suspend fun getAllCallsSince(since: Long): List<CallRecord>

    /** Updates duration + status for an existing auto-logged record.
     *  Uses a ±30s time window instead of exact calledAt match —
     *  prevents duplicate records when timestamps have millisecond drift. */
    @Query("UPDATE call_records SET duration = :duration, status = :status WHERE (phone = :phone OR SUBSTR(phone, -10) = SUBSTR(:phone, -10)) AND calledAt >= :calledAtFrom AND calledAt <= :calledAtTo")
    suspend fun updateDurationAndStatus(phone: String, calledAtFrom: Long, calledAtTo: Long, duration: Long, status: String)

    /** Deletes a record by phone + time window (used to remove false-trigger auto-log). */
    @Query("DELETE FROM call_records WHERE (phone = :phone OR SUBSTR(phone, -10) = SUBSTR(:phone, -10)) AND calledAt >= :calledAtFrom AND calledAt <= :calledAtTo")
    suspend fun deleteByPhoneAndTime(phone: String, calledAtFrom: Long, calledAtTo: Long)

    /** Auto-cleanup: delete records older than [cutoffMs] to free local storage. */
    @Query("DELETE FROM call_records WHERE calledAt < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long)

    /** Returns count of all records — used to decide if cleanup is needed. */
    @Query("SELECT COUNT(*) FROM call_records")
    suspend fun totalCount(): Int

    /** Startup healer: find all duration=0 records in last [since] ms — to fix from CallLog. */
    @Query("SELECT * FROM call_records WHERE duration = 0 AND calledAt >= :since ORDER BY calledAt DESC")
    suspend fun getZeroDurationRecent(since: Long): List<CallRecord>

    /** Update duration only (keep existing status) — used by silent background fixer. */
    @Query("UPDATE call_records SET duration = :duration WHERE phone = :phone AND calledAt >= :calledAtFrom AND calledAt <= :calledAtTo AND duration = 0")
    suspend fun updateDurationIfZero(phone: String, calledAtFrom: Long, calledAtTo: Long, duration: Long)
}

// ── Convenience wrappers: callers use (phone, calledAt) — window computed here ──────────────
// Window = 10 seconds (10,000 ms) — handles millisecond drift between app dial time & CallLog,
// while ensuring distinct calls made even 15-30s apart are saved as separate records!
private const val WINDOW_MS = 10_000L   // 10 seconds

suspend fun CallRecordDao.updateDurationAndStatus(
    phone: String, calledAt: Long, duration: Long, status: String
) = updateDurationAndStatus(phone, calledAt - WINDOW_MS, calledAt + WINDOW_MS, duration, status)

suspend fun CallRecordDao.getByPhoneAndTime(
    phone: String, calledAt: Long
) = getByPhoneAndTime(phone, calledAt - WINDOW_MS, calledAt + WINDOW_MS)

suspend fun CallRecordDao.deleteByPhoneAndTime(
    phone: String, calledAt: Long
) = deleteByPhoneAndTime(phone, calledAt - WINDOW_MS, calledAt + WINDOW_MS)