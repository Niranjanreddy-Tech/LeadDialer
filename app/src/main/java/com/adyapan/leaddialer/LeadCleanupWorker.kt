package com.adyapan.leaddialer

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await

/**
 * LeadCleanupWorker - Har 7 din mein ek baar chalta hai.
 * Sirf non-sales leads (salesDone=false) jo 7 din se purani hain unhe delete karta hai.
 * RTDB + Firestore + Local Room DB teeno jagah se clean karta hai.
 * salesDone=true leads kabhi delete nahi honge (business records hain).
 */
class LeadCleanupWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        const val WORK_NAME = "lead_cleanup_7day"
        private const val TAG = "LeadCleanupWorker"
        private const val RETENTION_DAYS = 7L
    }

    override suspend fun doWork(): Result {
        return try {
            val uid = FirebaseAuth.getInstance().currentUser?.uid
            if (uid == null) {
                Log.d(TAG, "No user logged in, skipping cleanup.")
                return Result.success()
            }

            val cutoffMs = System.currentTimeMillis() - (RETENTION_DAYS * 24 * 60 * 60 * 1000L)
            var deletedRtdb = 0
            var deletedFirestore = 0

            // Step 1: RTDB cleanup - rtdb_leads/{uid}/
            try {
                val rtdbRef = FirebaseDatabase.getInstance()
                    .getReference("rtdb_leads")
                    .child(uid)
                val rtdbSnap = rtdbRef.get().await()
                for (child in rtdbSnap.children) {
                    val updatedAt = child.child("updatedAt").getValue(Long::class.java) ?: 0L
                    val calledAt  = child.child("calledAt").getValue(Long::class.java) ?: 0L
                    val createdAt = child.child("createdAt").getValue(Long::class.java) ?: 0L
                    val timestamp = maxOf(updatedAt, calledAt, createdAt)
                    val salesDone = child.child("salesDone").getValue(Boolean::class.java) ?: false
                    if (!salesDone && timestamp > 0L && timestamp < cutoffMs) {
                        child.ref.removeValue().await()
                        deletedRtdb++
                    }
                }
                Log.d(TAG, "RTDB cleanup: $deletedRtdb leads deleted.")
            } catch (e: Exception) {
                Log.e(TAG, "RTDB cleanup failed: ${e.message}")
            }

            // Step 2: Firestore cleanup - leads collection
            try {
                val db = FirebaseFirestore.getInstance()
                val snap = db.collection("leads")
                    .whereEqualTo("userId", uid)
                    .whereEqualTo("salesDone", false)
                    .get().await()

                val batch = db.batch()
                var batchCount = 0
                for (doc in snap.documents) {
                    val updatedAt: Long = doc.getTimestamp("updatedAt")?.toDate()?.time
                        ?: doc.getLong("updatedAt") ?: 0L
                    if (updatedAt > 0L && updatedAt < cutoffMs) {
                        batch.delete(doc.reference)
                        batchCount++
                        deletedFirestore++
                        if (batchCount >= 500) { batch.commit().await(); batchCount = 0 }
                    }
                }
                if (batchCount > 0) batch.commit().await()
                Log.d(TAG, "Firestore cleanup: $deletedFirestore leads deleted.")
            } catch (e: Exception) {
                Log.e(TAG, "Firestore cleanup failed: ${e.message}")
            }

            // Step 3: Room DB cleanup
            try {
                AppDatabase.getInstance(applicationContext).leadDao().deleteOldCalledLeads(cutoffMs)
                Log.d(TAG, "Room DB cleanup done.")
            } catch (e: Exception) {
                Log.e(TAG, "Room DB cleanup failed: ${e.message}")
            }

            Log.d(TAG, "LeadCleanupWorker done: RTDB=$deletedRtdb, Firestore=$deletedFirestore")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "LeadCleanupWorker failed: ${e.message}", e)
            Result.retry()
        }
    }
}
