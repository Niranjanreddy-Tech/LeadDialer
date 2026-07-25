package com.adyapan.leaddialer

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FirestoreSource {

    private const val TAG = "FirestoreSource"

    private val db   = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private val rtdb = FirebaseDatabase.getInstance().getReference("rtdb_leads")

    private val leadsCol      = db.collection("leads")
    private val callsCol      = db.collection("callRecords")
    private val attendanceCol = db.collection("attendance")
    private val adminsCol     = db.collection("admins")
    private val usersCol      = db.collection("users")
    private val leavesCol     = db.collection("leaveRequests")
    private val salesCol      = db.collection("sales")

    @Volatile private var adminChecked = false
    @Volatile var isAdmin = false
        private set
    @Volatile var isHR = false
        private set

    fun setAdminStatus(isUserAdmin: Boolean) {
        isAdmin = isUserAdmin
        adminChecked = true
        Log.d(TAG, "setAdminStatus: isAdmin=$isAdmin")
    }

    fun setHRStatus(isUserHR: Boolean, context: Context? = null) {
        isHR = isUserHR
        context?.getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putBoolean("is_hr_user", isUserHR)
            ?.apply()
        Log.d(TAG, "setHRStatus: isHR=$isHR")
    }

    fun clearAdminStatus(context: Context? = null) {
        isAdmin = false
        isHR = false
        adminChecked = false
        context?.getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putBoolean("is_hr_user", false)
            ?.apply()
        Log.d(TAG, "clearAdminStatus: Reset admin/HR flags")
    }


    private fun currentUid(): String? = auth.currentUser?.uid

    private fun leadDocId(uid: String, phone: String) =
        "${uid}_${phone.filter { it.isDigit() }}"

    private fun callDocId(uid: String, phone: String, calledAt: Long): String {
        val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
        val timeBucket = (calledAt / 300_000L) * 300_000L // 5-minute bucket prevents duplicates across ring/end/popup
        return "${uid}_${cleanPhone}_$timeBucket"
    }

    private fun attendDocId(uid: String, date: String) =
        "${uid}_${date.replace("/", "-")}"

    fun getLeadCountersState(status: String?, salesDone: Boolean): Map<String, Long> {
        val stats = mutableMapOf<String, Long>()
        stats["total"] = 1L
        val isCalled = (status != null && status != "Pending" && status.isNotBlank())
        if (isCalled) {
            stats["pending"] = 0L
            if (status == "Interested" || status == "Connected" || status == "Not Interested" || (status?.startsWith("Not Interested") == true)) {
                stats["connected"] = 1L
            } else {
                stats["connected"] = 0L
            }
            if (status == "Interested" || status == "Connected") {
                stats["interested"] = 1L
            } else {
                stats["interested"] = 0L
            }
        } else {
            stats["pending"] = 1L
            stats["connected"] = 0L
            stats["interested"] = 0L
        }
        stats["salesDone"] = if (salesDone) 1L else 0L
        return stats
    }

    fun adjustLeadCounters(userId: String, diffs: Map<String, Long>) {
        val ref = FirebaseDatabase.getInstance().getReference("rtdb_counters").child(userId)
        ref.runTransaction(object : com.google.firebase.database.Transaction.Handler {
            override fun doTransaction(currentData: com.google.firebase.database.MutableData): com.google.firebase.database.Transaction.Result {
                diffs.forEach { (key, delta) ->
                    val curVal = (currentData.child(key).value as? Number)?.toLong() ?: 0L
                    currentData.child(key).value = curVal + delta
                }
                return com.google.firebase.database.Transaction.success(currentData)
            }
            override fun onComplete(error: com.google.firebase.database.DatabaseError?, committed: Boolean, currentData: com.google.firebase.database.DataSnapshot?) {}
        })
    }

    /** Fetches display name of an employee by their UID from the users collection. */
    suspend fun getEmployeeDisplayName(uid: String): String {
        return try {
            val doc = usersCol.document(uid).get().await()
            doc.getString("displayName")?.takeIf { it.isNotBlank() }
                ?: doc.getString("name")?.takeIf { it.isNotBlank() }
                ?: doc.getString("email")?.substringBefore("@")
                ?: "Employee"
        } catch (e: Exception) {
            Log.e(TAG, "getEmployeeDisplayName error: ${e.message}")
            "Employee"
        }
    }

    /** Fetches email of an employee by their UID from the users collection. */
    suspend fun getEmployeeEmail(uid: String): String? {
        return try {
            val doc = usersCol.document(uid).get().await()
            doc.getString("email")
        } catch (e: Exception) {
            Log.e(TAG, "getEmployeeEmail error: ${e.message}")
            null
        }
    }

    suspend fun saveLead(lead: Lead): String? {
        val uid = currentUid() ?: return null
        val docId = leadDocId(uid, lead.phone)

        val targetUserId = lead.calledBy.ifBlank { uid }
        val isPremium = lead.salesDone

        return try {
            val user = auth.currentUser
            val empName = user?.displayName?.takeIf { it.isNotBlank() }
                ?: user?.email?.substringBefore("@") ?: "Employee"

            val data = hashMapOf<String, Any>(
                "userId"       to targetUserId,
                "employeeName" to empName,
                "email"        to (user?.email ?: ""),
                "name"         to lead.name,
                "phone"        to lead.phone.filter { it.isDigit() },
                "status"       to lead.status,
                "notes"        to lead.notes,
                "calledAt"     to lead.calledAt,
                "duration"     to lead.duration,
                "collegeName"  to lead.collegeName,
                "collegeCity"  to lead.collegeCity,
                "calledBy"     to lead.calledBy,
                "salesDone"    to lead.salesDone,
                "updatedAt"    to FieldValue.serverTimestamp()
            )

            // ── STEP 1: Fetch old status to compute counter delta ──
            var oldStats: Map<String, Long>? = null
            try {
                val oldSnap = rtdb.child(targetUserId).child(docId).get().await()
                if (oldSnap.exists()) {
                    val oldMap = oldSnap.value as? Map<*, *>
                    val oldStatus = oldMap?.get("status")?.toString()
                    val oldSalesDone = (oldMap?.get("salesDone") as? Boolean) ?: false
                    oldStats = getLeadCountersState(oldStatus, oldSalesDone)
                } else {
                    val fsDoc = leadsCol.document(docId).get().await()
                    if (fsDoc.exists()) {
                        val oldStatus = fsDoc.getString("status")
                        val oldSalesDone = fsDoc.getBoolean("salesDone") ?: false
                        oldStats = getLeadCountersState(oldStatus, oldSalesDone)
                    }
                }
            } catch (ce: Exception) {
                Log.w(TAG, "saveLead: Failed to fetch old state for counters, assuming new: ${ce.message}")
            }

            val newStats = getLeadCountersState(lead.status, lead.salesDone)
            val diffs = mutableMapOf<String, Long>()
            if (oldStats != null) {
                newStats.forEach { (k, v) ->
                    diffs[k] = v - (oldStats[k] ?: 0L)
                }
            } else {
                diffs.putAll(newStats)
            }
            adjustLeadCounters(targetUserId, diffs)

            // ── STEP 2: Save lead content ──
            if (isPremium) {
                leadsCol.document(docId).set(data, SetOptions.merge()).await()
                salesCol.document(docId).set(data, SetOptions.merge()).await()
                rtdb.child(targetUserId).child(docId).removeValue().await()
                Log.d(TAG, "saveLead (Premium) OK: $docId")
            } else {
                val rtdbData = data.toMutableMap()
                rtdbData["updatedAt"] = System.currentTimeMillis()
                rtdb.child(targetUserId).child(docId).setValue(rtdbData).await()
                leadsCol.document(docId).delete().await()
                salesCol.document(docId).delete().await()
                Log.d(TAG, "saveLead (RTDB) OK: $docId")
            }
            docId
        } catch (e: Exception) {
            Log.e(TAG, "saveLead error: ${e.message}")
            null
        }
    }

    suspend fun saveLeadsBatch(leads: List<Lead>, targetUserId: String? = null): Boolean {
        if (leads.isEmpty()) return true
        val uid = targetUserId ?: currentUid() ?: return false
        val user = auth.currentUser
        val empName = if (targetUserId == null) {
            user?.displayName?.takeIf { it.isNotBlank() } ?: user?.email?.substringBefore("@") ?: "Employee"
        } else {
            try {
                getEmployeeDisplayName(targetUserId)
            } catch (e: Exception) {
                "Employee"
            }
        }

        return try {
            // Update counters in batch (assuming new leads)
            val batchDiffs = mutableMapOf<String, Long>()
            leads.forEach { lead ->
                val leadStats = getLeadCountersState(lead.status, lead.salesDone)
                leadStats.forEach { (k, v) ->
                    batchDiffs[k] = (batchDiffs[k] ?: 0L) + v
                }
            }
            adjustLeadCounters(uid, batchDiffs)

            val targetRef = rtdb.child(uid)
            leads.chunked(400).forEach { chunk ->
                val updates = mutableMapOf<String, Any>()
                chunk.forEach { lead ->
                    val docId = leadDocId(uid, lead.phone)
                    val rtdbData = hashMapOf<String, Any>(
                        "userId"       to uid,
                        "employeeName" to empName,
                        "email"        to (if (targetUserId == null) user?.email ?: "" else ""),
                        "name"         to lead.name,
                        "phone"        to lead.phone.filter { it.isDigit() },
                        "status"       to lead.status,
                        "notes"        to lead.notes,
                        "calledAt"     to lead.calledAt,
                        "duration"     to lead.duration,
                        "collegeName"  to lead.collegeName,
                        "collegeCity"  to lead.collegeCity,
                        "calledBy"     to lead.calledBy,
                        "salesDone"    to lead.salesDone,
                        "updatedAt"    to System.currentTimeMillis()
                    )
                    updates[docId] = rtdbData
                }
                targetRef.updateChildren(updates).await()
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveLeadsBatch error: ${e.message}")
            false
        }
    }

    suspend fun deleteLead(phone: String): Boolean {
        val uid = currentUid() ?: return false
        val docId = leadDocId(uid, phone)
        return try {
            var oldStats: Map<String, Long>? = null
            try {
                val oldSnap = rtdb.child(uid).child(docId).get().await()
                if (oldSnap.exists()) {
                    val oldMap = oldSnap.value as? Map<*, *>
                    val oldStatus = oldMap?.get("status")?.toString()
                    val oldSalesDone = (oldMap?.get("salesDone") as? Boolean) ?: false
                    oldStats = getLeadCountersState(oldStatus, oldSalesDone)
                } else {
                    val fsDoc = leadsCol.document(docId).get().await()
                    if (fsDoc.exists()) {
                        val oldStatus = fsDoc.getString("status")
                        val oldSalesDone = fsDoc.getBoolean("salesDone") ?: false
                        oldStats = getLeadCountersState(oldStatus, oldSalesDone)
                    }
                }
            } catch (ce: Exception) {
                Log.w(TAG, "deleteLead: Failed to fetch old state for counters: ${ce.message}")
            }

            if (oldStats != null) {
                val diffs = oldStats.mapValues { -it.value }
                adjustLeadCounters(uid, diffs)
            }

            leadsCol.document(docId).delete().await()
            rtdb.child(uid).child(docId).removeValue().await()
            Log.d(TAG, "deleteLead OK: $docId")
            true
        } catch (e: Exception) {
            Log.e(TAG, "deleteLead error: ${e.message}")
            false
        }
    }


    suspend fun deleteAllLeads(): Boolean {
        val uid = currentUid() ?: return false
        return try {
            // Reset counters to 0
            val ref = FirebaseDatabase.getInstance().getReference("rtdb_counters").child(uid)
            ref.setValue(mapOf(
                "total" to 0L,
                "connected" to 0L,
                "interested" to 0L,
                "pending" to 0L,
                "salesDone" to 0L
            )).await()

            val snapshot = leadsCol.whereEqualTo("userId", uid).get().await()
            snapshot.documents.chunked(400).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { doc -> batch.delete(doc.reference) }
                batch.commit().await()
            }
            rtdb.child(uid).removeValue().await()
            Log.d(TAG, "deleteAllLeads OK: uid=$uid")
            true
        } catch (e: Exception) {
            Log.e(TAG, "deleteAllLeads error: ${e.message}")
            false
        }
    }


    suspend fun fetchLeadsOnce(statusFilter: String? = null, limitVal: Int? = null): List<Lead> {
        val uid = currentUid() ?: return emptyList()
        return try {
            var query: Query = if (isAdmin) leadsCol else leadsCol.whereEqualTo("userId", uid)

            if (!statusFilter.isNullOrBlank() && statusFilter != "All") {
                if (statusFilter == "Sales") {
                    query = query.whereEqualTo("salesDone", true)
                } else {
                    query = query.whereEqualTo("status", statusFilter)
                }
            }

            if (limitVal != null) {
                // Ensure query is ordered by updatedAt to get the latest synced leads
                query = query.orderBy("updatedAt", Query.Direction.DESCENDING).limit(limitVal.toLong())
            }

            val snapshot = query.get().await()
            snapshot.documents.mapNotNull { doc ->
                runCatching {
                    Lead(
                        id          = 0,
                        name        = doc.getString("name")        ?: "",
                        phone       = doc.getString("phone")       ?: "",
                        status      = doc.getString("status")      ?: "Pending",
                        notes       = doc.getString("notes")       ?: "",
                        calledAt    = doc.getLong("calledAt")      ?: 0L,
                        duration    = (doc.getLong("duration")     ?: 0L).toInt(),
                        firestoreId = doc.id,
                        collegeName = doc.getString("collegeName") ?: "",
                        collegeCity = doc.getString("collegeCity") ?: "",
                        isHotLead   = false,
                        calledBy    = doc.getString("calledBy")    ?: "",
                        salesDone   = doc.getBoolean("salesDone")  ?: false,
                        updatedAt   = doc.getLong("updatedAt")     ?: 0L
                    )
                }.getOrNull()
            }
        } catch (e: Exception) {
            Log.e(TAG, "fetchLeadsOnce error: ${e.message}")
            emptyList()
        }
    }

    suspend fun performLeadRetentionCleanup(uid: String) {
        try {
            val sevenDaysAgo = System.currentTimeMillis() - (7L * 24 * 60 * 60 * 1000)
            
            // 1. Cleanup RTDB Leads older than 7 days that are NOT important (salesDone, Interested, Hot)
            val targetRef = rtdb.child(uid)
            val snapshot = targetRef.get().await()
            val updates = mutableMapOf<String, Any?>()
            
            snapshot.children.forEach { leadNode ->
                val map = leadNode.value as? Map<*, *>
                if (map != null) {
                    val calledAt = (map["calledAt"] as? Number)?.toLong() ?: 0L
                    val updatedAt = (map["updatedAt"] as? Number)?.toLong() ?: 0L
                    val salesDone = (map["salesDone"] as? Boolean) ?: false
                    val status = map["status"]?.toString() ?: "Pending"
                    
                    val isImportant = salesDone || status == "Interested" || status == "Hot" || status == "Sales Done" || status == "Sale Done"
                    val leadTime = if (calledAt > 0) calledAt else updatedAt
                    if (leadTime > 0 && leadTime < sevenDaysAgo && !isImportant) {
                        updates[leadNode.key ?: ""] = null
                    }
                }
            }
            if (updates.isNotEmpty()) {
                targetRef.updateChildren(updates).await()
                Log.d(TAG, "performLeadRetentionCleanup (RTDB): deleted ${updates.size} old leads for user $uid")
            }

            // 2. Cleanup Firestore Leads older than 7 days that are NOT important (just in case)
            val fsSnapshot = leadsCol.whereEqualTo("userId", uid).get().await()
            val batch = db.batch()
            var hasFsUpdates = false
            fsSnapshot.documents.forEach { doc ->
                val calledAt = doc.getLong("calledAt") ?: 0L
                val updatedAt = doc.getLong("updatedAt") ?: doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
                val salesDone = doc.getBoolean("salesDone") ?: false
                val status = doc.getString("status") ?: "Pending"
                
                val isImportant = salesDone || status == "Interested" || status == "Hot" || status == "Sales Done" || status == "Sale Done"
                val leadTime = if (calledAt > 0) calledAt else updatedAt
                if (leadTime > 0 && leadTime < sevenDaysAgo && !isImportant) {
                    batch.delete(doc.reference)
                    hasFsUpdates = true
                }
            }
            if (hasFsUpdates) {
                batch.commit().await()
                Log.d(TAG, "performLeadRetentionCleanup (Firestore): deleted old non-important leads")
            }
        } catch (e: Exception) {
            Log.e(TAG, "performLeadRetentionCleanup error: ${e.message}")
        }
    }

    /** One-time fetch of all RTDB leads for the current user (used on app start to populate Room DB). */
    suspend fun fetchRtdbLeadsOnce(statusFilter: String? = null, limitVal: Int? = null): List<Lead> {
        val uid = currentUid() ?: return emptyList()
        if (!isAdmin) {
            performLeadRetentionCleanup(uid)
        }
        return try {
            val targetRef = if (isAdmin) rtdb else rtdb.child(uid)
            var query: com.google.firebase.database.Query = targetRef

            if (!statusFilter.isNullOrBlank() && statusFilter != "All") {
                if (statusFilter == "Sales") {
                    query = targetRef.orderByChild("salesDone").equalTo(true)
                } else {
                    query = targetRef.orderByChild("status").equalTo(statusFilter)
                }
            } else if (limitVal != null) {
                query = targetRef.orderByChild("updatedAt").limitToLast(limitVal)
            }

            val snapshot = query.get().await()
            val list = mutableListOf<Lead>()
            if (isAdmin && (statusFilter.isNullOrBlank() || statusFilter == "All") && limitVal == null) {
                snapshot.children.forEach { userNode ->
                    userNode.children.forEach { leadNode ->
                        parseRtdbLead(leadNode.key ?: "", leadNode.value as? Map<*, *>)?.let { list.add(it) }
                    }
                }
            } else {
                snapshot.children.forEach { leadNode ->
                    parseRtdbLead(leadNode.key ?: "", leadNode.value as? Map<*, *>)?.let { list.add(it) }
                }
            }
            Log.d(TAG, "fetchRtdbLeadsOnce: ${list.size} leads")
            list
        } catch (e: Exception) {
            Log.e(TAG, "fetchRtdbLeadsOnce error: ${e.message}")
            emptyList()
        }
    }


    private fun parseRtdbLead(docId: String, map: Map<*, *>?): Lead? {
        if (map == null) return null
        return runCatching {
            Lead(
                id          = 0,
                name        = map["name"]?.toString()        ?: "",
                phone       = map["phone"]?.toString()       ?: "",
                status      = map["status"]?.toString()      ?: "Pending",
                notes       = map["notes"]?.toString()       ?: "",
                calledAt    = (map["calledAt"] as? Number)?.toLong() ?: 0L,
                duration    = (map["duration"] as? Number)?.toInt()  ?: 0,
                firestoreId = docId,
                collegeName = map["collegeName"]?.toString() ?: "",
                collegeCity = map["collegeCity"]?.toString() ?: "",
                isHotLead   = false,
                calledBy    = map["calledBy"]?.toString()    ?: "",
                salesDone   = (map["salesDone"] as? Boolean) ?: false,
                updatedAt   = (map["updatedAt"] as? Number)?.toLong() ?: 0L
            )
        }.getOrNull()
    }

    fun leadsFlow(): Flow<List<Lead>> = callbackFlow {
        val uid = currentUid()
        if (uid == null) {
            close()
            return@callbackFlow
        }
        
        var firestoreLeads = emptyList<Lead>()
        var rtdbLeads = emptyList<Lead>()

        fun emitCombined() {
            trySend(firestoreLeads + rtdbLeads)
        }

        // 1. Listen to Firestore (High-value leads)
        val query: Query = if (isAdmin) leadsCol else leadsCol.whereEqualTo("userId", uid)
        val registration = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.e(TAG, "leadsFlow firestore error: ${error.message}")
                return@addSnapshotListener
            }
            firestoreLeads = snapshot?.documents?.mapNotNull { doc ->
                runCatching {
                    Lead(
                        id          = 0,
                        name        = doc.getString("name")        ?: "",
                        phone       = doc.getString("phone")       ?: "",
                        status      = doc.getString("status")      ?: "Pending",
                        notes       = doc.getString("notes")       ?: "",
                        calledAt    = doc.getLong("calledAt")      ?: 0L,
                        duration    = (doc.getLong("duration")     ?: 0L).toInt(),
                        firestoreId = doc.id,
                        collegeName = doc.getString("collegeName") ?: "",
                        collegeCity = doc.getString("collegeCity") ?: "",
                        isHotLead   = false,
                        calledBy    = doc.getString("calledBy")    ?: "",
                        salesDone   = doc.getBoolean("salesDone")  ?: false
                    )
                }.getOrNull()
            } ?: emptyList()
            emitCombined()
        }

        // 2. Listen to RTDB (Pending/Raw leads)
        val targetRef = if (isAdmin) rtdb else rtdb.child(uid)
        val rtdbListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val list = mutableListOf<Lead>()
                if (isAdmin) {
                    snapshot.children.forEach { userNode ->
                        userNode.children.forEach { leadNode ->
                            val map = leadNode.value as? Map<*, *>
                            parseRtdbLead(leadNode.key ?: "", map)?.let { list.add(it) }
                        }
                    }
                } else {
                    snapshot.children.forEach { leadNode ->
                        val map = leadNode.value as? Map<*, *>
                        parseRtdbLead(leadNode.key ?: "", map)?.let { list.add(it) }
                    }
                }
                rtdbLeads = list
                emitCombined()
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "rtdb error: ${error.message}")
            }
        }
        targetRef.addValueEventListener(rtdbListener)

        awaitClose { 
            registration.remove() 
            targetRef.removeEventListener(rtdbListener)
        }
    }

    /**
     * Update the salesDone flag for a lead.
     * Handles both Firestore-stored leads and RTDB-stored (Pending/bulk) leads.
     * When marking salesDone=true, a RTDB lead is promoted to Firestore.
     */
    suspend fun updateSalesDone(firestoreId: String, salesDone: Boolean, employeeUid: String? = null): Boolean {
        val uid = currentUid() ?: return false
        val targetUid = employeeUid ?: uid

        try {
            // ── Try Firestore first (Hot/Interested leads live here) ──────────────
            var inFirestore = false
            var oldStats: Map<String, Long>? = null
            try {
                val docSnap = leadsCol.document(firestoreId).get().await()
                inFirestore = docSnap.exists()
                if (inFirestore) {
                    val oldStatus = docSnap.getString("status")
                    val oldSalesDone = docSnap.getBoolean("salesDone") ?: false
                    oldStats = getLeadCountersState(oldStatus, oldSalesDone)
                }
            } catch (e: Exception) {
                Log.w(TAG, "updateSalesDone: Firestore get failed, moving to RTDB. Error: ${e.message}")
                inFirestore = false
            }

            if (inFirestore) {
                leadsCol.document(firestoreId)
                    .update(
                        "salesDone", salesDone,
                        "updatedAt", FieldValue.serverTimestamp()
                    ).await()
                if (salesDone) {
                    val freshDoc = leadsCol.document(firestoreId).get().await()
                    val freshData = freshDoc.data
                    if (freshData != null) {
                        salesCol.document(firestoreId).set(freshData, SetOptions.merge()).await()
                    }
                } else {
                    salesCol.document(firestoreId).delete().await()
                }

                // Adjust counters
                if (oldStats != null) {
                    val docSnap = leadsCol.document(firestoreId).get().await()
                    val newStatus = docSnap.getString("status")
                    val newStats = getLeadCountersState(newStatus, salesDone)
                    val diffs = oldStats.keys.associateWith { k -> (newStats[k] ?: 0L) - (oldStats[k] ?: 0L) }
                    adjustLeadCounters(targetUid, diffs)
                }

                Log.d(TAG, "updateSalesDone (Firestore) OK: $firestoreId → $salesDone")
                return true
            }

            // ── Firestore doc not found → lead is in RTDB ────────────────────
            Log.d(TAG, "updateSalesDone: not in Firestore, trying RTDB for $firestoreId")
            val rtdbRef = rtdb.child(targetUid).child(firestoreId)
            val rtdbSnap = rtdbRef.get().await()

            if (!rtdbSnap.exists()) {
                Log.e(TAG, "updateSalesDone: doc not found in Firestore OR RTDB — $firestoreId")
                return false
            }

            val map = rtdbSnap.value as? Map<*, *> ?: return false
            val oldStatus = map["status"]?.toString()
            val oldSalesDone = (map["salesDone"] as? Boolean) ?: false
            val rtdbOldStats = getLeadCountersState(oldStatus, oldSalesDone)

            if (salesDone) {
                // Promote to Firestore so it becomes a "premium" lead
                val data = hashMapOf<String, Any>(
                    "userId"       to (map["userId"]?.toString()       ?: targetUid),
                    "employeeName" to (map["employeeName"]?.toString() ?: ""),
                    "email"        to (map["email"]?.toString()        ?: ""),
                    "name"         to (map["name"]?.toString()         ?: ""),
                    "phone"        to (map["phone"]?.toString()        ?: ""),
                    "status"       to (map["status"]?.toString()       ?: "Pending"),
                    "notes"        to (map["notes"]?.toString()        ?: ""),
                    "calledAt"     to ((map["calledAt"] as? Number)?.toLong() ?: 0L),
                    "duration"     to ((map["duration"] as? Number)?.toLong() ?: 0L),
                    "collegeName"  to (map["collegeName"]?.toString()  ?: ""),
                    "collegeCity"  to (map["collegeCity"]?.toString()  ?: ""),
                    "isHotLead"    to false,
                    "calledBy"     to (map["calledBy"]?.toString()     ?: ""),
                    "salesDone"    to true,
                    "updatedAt"    to FieldValue.serverTimestamp()
                )
                leadsCol.document(firestoreId).set(data, SetOptions.merge()).await()
                salesCol.document(firestoreId).set(data, SetOptions.merge()).await()
                rtdbRef.removeValue().await()          // remove from RTDB after promoting
                
                // Adjust counters
                val newStats = getLeadCountersState(oldStatus, true)
                val diffs = rtdbOldStats.keys.associateWith { k -> (newStats[k] ?: 0L) - (rtdbOldStats[k] ?: 0L) }
                adjustLeadCounters(targetUid, diffs)
                
                Log.d(TAG, "updateSalesDone: RTDB lead promoted to Firestore — $firestoreId")
            } else {
                // Just flip the flag in RTDB (no promotion needed)
                rtdbRef.child("salesDone").setValue(false).await()
                rtdbRef.child("updatedAt").setValue(System.currentTimeMillis()).await()
                salesCol.document(firestoreId).delete().await()
                
                // Adjust counters
                val newStats = getLeadCountersState(oldStatus, false)
                val diffs = rtdbOldStats.keys.associateWith { k -> (newStats[k] ?: 0L) - (rtdbOldStats[k] ?: 0L) }
                adjustLeadCounters(targetUid, diffs)
                
                Log.d(TAG, "updateSalesDone (RTDB) OK: $firestoreId → false")
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "updateSalesDone error: ${e.message}")
            return false
        }
    }

    private val rtdbCalls = FirebaseDatabase.getInstance().getReference("callRecords")

    suspend fun saveCallRecord(record: CallRecord): Boolean {
        val uid = currentUid() ?: return false
        val docId = callDocId(uid, record.phone, record.calledAt)
        return try {
            val data = hashMapOf(
                "userId"        to uid,
                "name"          to record.name,
                "phone"         to record.phone.filter { it.isDigit() },
                "status"        to record.status,
                "duration"      to record.duration,
                "calledAt"      to record.calledAt,
                "note"          to record.note,          // Custom message for admin to see
                "aiSummary"     to record.aiSummary,     // Top 3 key takeaways
                "aiFullDetails" to record.aiFullDetails  // Full detailed breakdown
            )

            // Check if this record already exists before writing
            // This prevents double-counting dailyStats when both auto-log AND popup call this
            val recordRef = rtdbCalls.child(uid).child(docId)
            val existingSnap = recordRef.get().await()
            val isNewRecord  = !existingSnap.exists()

            // Always update/set the record data (idempotent — same docId overwrites)
            recordRef.setValue(data).await()
            Log.d(TAG, "saveCallRecord (RTDB) OK: $docId | isNew=$isNewRecord")

            // Only increment dailyStats counter for NEW records
            // If record already exists (auto-log was counted), just update data — no double count
            if (isNewRecord) {
                val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(record.calledAt))
                val statsRef = FirebaseDatabase.getInstance().getReference("dailyStats").child(todayStr).child(uid)
                statsRef.runTransaction(object : com.google.firebase.database.Transaction.Handler {
                    override fun doTransaction(currentData: com.google.firebase.database.MutableData): com.google.firebase.database.Transaction.Result {
                        val count = (currentData.child("callCount").value as? Number)?.toLong() ?: 0L
                        val dur   = (currentData.child("callDuration").value as? Number)?.toLong() ?: 0L
                        val sales = (currentData.child("salesCount").value as? Number)?.toLong() ?: 0L

                        currentData.child("callCount").value = count + 1
                        currentData.child("callDuration").value = dur + record.duration
                        if (record.status == "Sales Done" || record.status == "Sale Done") {
                            currentData.child("salesCount").value = sales + 1
                        }
                        return com.google.firebase.database.Transaction.success(currentData)
                    }
                    override fun onComplete(error: com.google.firebase.database.DatabaseError?, committed: Boolean, currentData: com.google.firebase.database.DataSnapshot?) {}
                })
                Log.d(TAG, "dailyStats incremented for new record: $docId")
            } else {
                Log.d(TAG, "dailyStats NOT incremented — record already existed: $docId")
            }

            true
        } catch (e: Exception) {
            Log.e(TAG, "saveCallRecord (RTDB) error: ${e.message}")
            false
        }
    }

    /**
     * Batch push ALL call records for the current user to RTDB in ONE network call.
     *
     * Key = uid_phone_calledAt
     * Same phone called 50 times = 50 DIFFERENT timestamps = 50 DIFFERENT RTDB nodes.
     * No deduplication of calls — every attempt is stored.
     *
     * Example:
     *   9876543210 called at 11:00 → key: uid_9876543210_1715760000000
     *   9876543210 called at 11:15 → key: uid_9876543210_1715760900000  ← different!
     *   9876543210 called at 11:30 → key: uid_9876543210_1715761800000  ← different!
     */
    suspend fun saveCallRecordsBatch(records: List<CallRecord>): Boolean {
        if (records.isEmpty()) return true
        val uid = currentUid() ?: return false
        return try {
            val updates = mutableMapOf<String, Any>()
            records.forEach { record ->
                val docId = callDocId(uid, record.phone, record.calledAt)
                updates[docId] = hashMapOf(
                    "userId"        to uid,
                    "name"          to record.name,
                    "phone"         to record.phone.filter { it.isDigit() },
                    "status"        to record.status,
                    "duration"      to record.duration,
                    "calledAt"      to record.calledAt,
                    "note"          to record.note,
                    "aiSummary"     to record.aiSummary,
                    "aiFullDetails" to record.aiFullDetails
                )
            }
            // Single network call — all records at once
            rtdbCalls.child(uid).updateChildren(updates).await()
            Log.d(TAG, "saveCallRecordsBatch: ${records.size} records pushed in 1 RTDB call")
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveCallRecordsBatch error: ${e.message}")
            false
        }
    }



    suspend fun fetchCallRecordsOnce(): List<CallRecord> {
        val uid = currentUid() ?: return emptyList()
        val list = mutableListOf<CallRecord>()

        // ── Only RTDB — all new call records go here (old Firestore removed to save reads) ──
        try {
            val targetRef = if (isAdmin) rtdbCalls else rtdbCalls.child(uid)
            val rtdbSnap = targetRef.get().await()
            if (isAdmin) {
                rtdbSnap.children.forEach { userNode ->
                    userNode.children.forEach { callNode ->
                        parseRtdbCall(callNode.value as? Map<*, *>)?.let { list.add(it) }
                    }
                }
            } else {
                rtdbSnap.children.forEach { callNode ->
                    parseRtdbCall(callNode.value as? Map<*, *>)?.let { list.add(it) }
                }
            }
            Log.d(TAG, "fetchCallRecordsOnce (RTDB): ${list.size} records")
        } catch (e: Exception) {
            Log.e(TAG, "fetchCallRecordsOnce (RTDB) error: ${e.message}")
        }

        return list
    }

    private fun parseRtdbCall(map: Map<*, *>?): CallRecord? {
        if (map == null) return null
        return runCatching {
            CallRecord(
                id            = 0,
                name          = map["name"]?.toString() ?: "",
                phone         = map["phone"]?.toString() ?: "",
                status        = map["status"]?.toString() ?: "Not Connected",
                duration      = (map["duration"] as? Number)?.toLong() ?: 0L,
                calledAt      = (map["calledAt"] as? Number)?.toLong() ?: 0L,
                note          = map["note"]?.toString() ?: "",  // Custom employee note
                aiSummary     = map["aiSummary"]?.toString() ?: "",
                aiFullDetails = map["aiFullDetails"]?.toString() ?: ""
            )
        }.getOrNull()
    }

    fun callRecordsFlow(): Flow<List<CallRecord>> = callbackFlow {
        val uid = currentUid()
        if (uid == null) { close(); return@callbackFlow }

        // Sirf RTDB — har call apne unique callDocId (uid_phone_calledAt) se alag node hai
        val targetRef = if (isAdmin) rtdbCalls else rtdbCalls.child(uid)

        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val list = mutableListOf<CallRecord>()
                if (isAdmin) {
                    snapshot.children.forEach { userNode ->
                        userNode.children.forEach { callNode ->
                            parseRtdbCall(callNode.value as? Map<*, *>)?.let { list.add(it) }
                        }
                    }
                } else {
                    snapshot.children.forEach { callNode ->
                        parseRtdbCall(callNode.value as? Map<*, *>)?.let { list.add(it) }
                    }
                }
                trySend(list)
            }
            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "callRecordsFlow (RTDB) error: ${error.message}")
            }
        }

        targetRef.addValueEventListener(listener)
        awaitClose { targetRef.removeEventListener(listener) }
    }


    suspend fun saveAttendance(record: AttendanceRecord): Boolean {
        val uid = currentUid() ?: return false
        val docId = attendDocId(uid, record.date)
        return try {
            val data = hashMapOf(
                "userId"       to uid,
                "date"         to record.date,
                "punchInTime"  to record.punchInTime,
                "punchInMs"    to record.punchInMs,
                "isLate"       to record.isLate,
                "lateReason"   to record.lateReason,
                "totalCalls"   to record.totalCalls,
                "employeeName" to record.employeeName
            )
            attendanceCol.document(docId).set(data, SetOptions.merge()).await()
            Log.d(TAG, "saveAttendance OK: $docId")
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveAttendance error: ${e.message}")
            false
        }
    }

    private val rtdbExpectedSales = FirebaseDatabase.getInstance().getReference("expectedSales")

    suspend fun saveExpectedSales(date: String, expectedSales: Int): Boolean {
        val uid = currentUid() ?: return false
        return try {
            // Path: expectedSales/{userId}/{date} = expectedSales
            rtdbExpectedSales.child(uid).child(date.replace("/", "-")).setValue(expectedSales).await()
            Log.d(TAG, "saveExpectedSales OK: $expectedSales")
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveExpectedSales error: ${e.message}")
            false
        }
    }

    fun expectedSalesFlow(userId: String, date: String): Flow<Int> = callbackFlow {
        val ref = rtdbExpectedSales.child(userId).child(date.replace("/", "-"))
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val value = (snapshot.value as? Number)?.toInt() ?: 0
                trySend(value)
            }
            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "expectedSalesFlow error: ${error.message}")
            }
        }
        ref.addValueEventListener(listener)
        awaitClose { ref.removeEventListener(listener) }
    }


    suspend fun fetchAttendanceOnce(): List<AttendanceRecord> {
        val uid = currentUid() ?: return emptyList()
        return try {
            val query = if (isAdmin || isHR) attendanceCol
            else attendanceCol.whereEqualTo("userId", uid)
            val snapshot = query.get().await()
            snapshot.documents.mapNotNull { doc ->
                runCatching {
                    AttendanceRecord(
                        id           = 0,
                        date         = doc.getString("date")         ?: "",
                        punchInTime  = doc.getString("punchInTime")  ?: "",
                        punchInMs    = doc.getLong("punchInMs")      ?: 0L,
                        isLate       = doc.getBoolean("isLate")      ?: false,
                        lateReason   = doc.getString("lateReason")   ?: "",
                        totalCalls   = (doc.getLong("totalCalls")    ?: 0L).toInt(),
                        employeeName = doc.getString("employeeName") ?: ""
                    )
                }.getOrNull()
            }
        } catch (e: Exception) {
            Log.e(TAG, "fetchAttendanceOnce error: ${e.message}")
            emptyList()
        }
    }

    fun attendanceFlow(): Flow<List<AttendanceRecord>> = callbackFlow {
        val uid = currentUid()
        if (uid == null) { close(); return@callbackFlow }

        val query: Query = if (isAdmin || isHR) attendanceCol
        else attendanceCol.whereEqualTo("userId", uid)

        val registration = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.e(TAG, "attendanceFlow error: ${error.message}")
                return@addSnapshotListener
            }
            val records = snapshot?.documents?.mapNotNull { doc ->
                runCatching {
                    AttendanceRecord(
                        id           = 0,
                        date         = doc.getString("date")         ?: "",
                        punchInTime  = doc.getString("punchInTime")  ?: "",
                        punchInMs    = doc.getLong("punchInMs")      ?: 0L,
                        isLate       = doc.getBoolean("isLate")      ?: false,
                        lateReason   = doc.getString("lateReason")   ?: "",
                        totalCalls   = (doc.getLong("totalCalls")    ?: 0L).toInt(),
                        employeeName = doc.getString("employeeName") ?: ""
                    )
                }.getOrNull()
            } ?: emptyList()

            trySend(records)
        }
        awaitClose { registration.remove() }
    }


    suspend fun saveUserProfile(profile: UserProfile): Boolean {
        return try {
            val data = hashMapOf(
                "uid"              to profile.uid,
                "name"             to profile.name,
                "email"            to profile.email,
                "phone"            to profile.phone,
                "employeeId"       to profile.employeeId,
                "designation"      to profile.designation,
                "department"       to profile.department,
                "reportingManager" to profile.reportingManager,
                "workLocation"     to profile.workLocation,
                "dateOfJoining"    to profile.dateOfJoining,
                "dob"              to profile.dob,
                "updatedAt"        to FieldValue.serverTimestamp()
            )
            usersCol.document(profile.uid).set(data, SetOptions.merge()).await()
            Log.d(TAG, "saveUserProfile OK: ${profile.uid}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveUserProfile error: ${e.message}")
            false
        }
    }

    // ─── Leave Requests ────────────────────────────────────────────────────────

    /** Save a new leave request to Firestore. Returns the generated document ID or null on failure. */
    suspend fun saveLeaveRequest(context: Context, request: LeaveRequest): String? {
        val uid = currentUid()
        if (uid == null) {
            Log.e(TAG, "saveLeaveRequest: user not authenticated")
            return null
        }
        return try {
            val data = hashMapOf(
                "uid"             to uid,
                "employeeName"    to request.employeeName,
                "employeeEmail"   to request.employeeEmail,
                "leaveType"       to request.leaveType,
                "fromDate"        to request.fromDate,
                "toDate"          to request.toDate,
                "subject"         to request.subject,
                "reason"          to request.reason,
                "rejectionReason" to "",
                "status"          to "Pending",
                "documentUrl"     to request.documentUrl,
                "documentName"    to request.documentName,
                "appliedAt"       to FieldValue.serverTimestamp()
            )
            val docRef = leavesCol.add(data).await()
            Log.d(TAG, "saveLeaveRequest OK: ${docRef.id}")

            // ── Notify ALL admins via FCM ────────────────────────────────────────
            // Run in background — don't block the leave apply response
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    Log.d(TAG, "Leave FCM: Starting notification process")
                    // 1. Get all admin UIDs from "admins" collection
                    val adminSnap = db.collection("admins").get().await()
                    val adminUids = adminSnap.documents.map { it.id }
                    Log.d(TAG, "Leave FCM: Found ${adminUids.size} admins: $adminUids")

                    // 2. For each admin, get their FCM token from "users" collection
                    for (adminUid in adminUids) {
                        try {
                            val userDoc = db.collection("users").document(adminUid).get().await()
                            val token   = userDoc.getString("fcmToken")?.takeIf { it.isNotBlank() }
                            
                            if (token == null) {
                                Log.w(TAG, "Leave FCM: Token for admin $adminUid is null or empty!")
                                continue
                            }
                            Log.d(TAG, "Leave FCM: Found token for admin $adminUid: $token")

                            // 3. Send FCM notification via GAS
                            Log.d(TAG, "Leave FCM: Sending request to GAS for admin $adminUid")
                            GasNotificationSender.sendNotification(
                                context  = context,
                                token    = token,
                                title    = "🗓️ New Leave Request",
                                body     = "${request.employeeName} has applied for ${request.leaveType} " +
                                           "(${request.fromDate} to ${request.toDate})"
                            )
                            Log.d(TAG, "Leave FCM: notification call completed for admin: $adminUid")
                        } catch (e: Exception) {
                            Log.w(TAG, "Leave FCM: Failed to notify admin $adminUid: ${e.message}")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Leave FCM: Leave admin notification batch failed: ${e.message}")
                }
            }

            docRef.id
        } catch (e: Exception) {
            Log.e(TAG, "saveLeaveRequest FAILED: ${e.javaClass.simpleName} — ${e.message}")
            null
        }
    }

    /**
     * Admin-only: Update the status of a leave request.
     * @param leaveId Firestore document ID
     * @param newStatus "Approved" or "Rejected"
     */
    suspend fun updateLeaveStatus(leaveId: String, newStatus: String, rejectionReason: String = ""): Boolean {
        return try {
            val updates = hashMapOf<String, Any>(
                "status"     to newStatus,
                "reviewedAt" to FieldValue.serverTimestamp()
            )
            if (newStatus == "Rejected" && rejectionReason.isNotBlank()) {
                updates["rejectionReason"] = rejectionReason
            }
            leavesCol.document(leaveId).update(updates).await()
            Log.d(TAG, "updateLeaveStatus OK: $leaveId → $newStatus")
            true
        } catch (e: Exception) {
            Log.e(TAG, "updateLeaveStatus error: ${e.message}")
            false
        }
    }

    /**
     * Fetch holidays list from Firestore (collection "holidays").
     * Document ID is the date key "yyyy-MM-dd", and the document has a field "name" (String).
     */
    suspend fun fetchHolidaysOnce(): Map<String, String> {
        val fallback = mapOf(
            "2026-01-26" to "Republic Day",
            "2026-08-15" to "Independence Day",
            "2026-10-02" to "Gandhi Jayanti",
            "2026-12-25" to "Christmas"
        )
        return try {
            val snap = db.collection("holidays").get().await()
            val map = mutableMapOf<String, String>()
            map.putAll(fallback)
            for (doc in snap.documents) {
                val name = doc.getString("name") ?: "Holiday"
                map[doc.id] = name
            }
            map
        } catch (e: Exception) {
            Log.e(TAG, "fetchHolidaysOnce error: ${e.message}")
            fallback
        }
    }


    /** Real-time flow of leave requests for the current employee. */
    fun leaveRequestsFlow(): Flow<List<LeaveRequest>> = callbackFlow {
        val uid = currentUid()
        if (uid == null) { close(); return@callbackFlow }

        //  Using whereEqualTo + orderBy requires a Firestore composite index.
        // To avoid that setup burden, we filter by uid only and sort client-side.
        val query = if (isAdmin || isHR) leavesCol
        else leavesCol.whereEqualTo("uid", uid)

        val registration = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.e(TAG, "leaveRequestsFlow error: ${error.message}")
                return@addSnapshotListener
            }
            val requests = snapshot?.documents?.mapNotNull { doc ->
                runCatching {
                    LeaveRequest(
                        id              = doc.id,
                        uid             = doc.getString("uid")             ?: "",
                        employeeName    = doc.getString("employeeName")    ?: "",
                        employeeEmail   = doc.getString("employeeEmail")   ?: "",
                        leaveType       = doc.getString("leaveType")       ?: "",
                        fromDate        = doc.getString("fromDate")        ?: "",
                        toDate          = doc.getString("toDate")          ?: "",
                        subject         = doc.getString("subject")         ?: "",
                        reason          = doc.getString("reason")          ?: "",
                        rejectionReason = doc.getString("rejectionReason") ?: "",
                        status          = doc.getString("status")          ?: "Pending",
                        appliedAt       = doc.getTimestamp("appliedAt")?.toDate()?.time ?: 0L,
                        documentUrl     = doc.getString("documentUrl")     ?: "",
                        documentName    = doc.getString("documentName")    ?: ""
                    )
                }.getOrNull()
            } ?: emptyList()

            // Sort newest-first on the client side (no composite index needed)
            trySend(requests.sortedByDescending { it.appliedAt })
        }
        awaitClose { registration.remove() }
    }

    fun userProfileFlow(uid: String): Flow<UserProfile?> = callbackFlow {
        val registration = usersCol.document(uid).addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.e(TAG, "userProfileFlow error: ${error.message}")
                trySend(null)
                return@addSnapshotListener
            }
            if (snapshot != null && snapshot.exists()) {
                val profile = UserProfile(
                    uid              = snapshot.id,
                    name             = snapshot.getString("name")             ?: "",
                    email            = snapshot.getString("email")            ?: "",
                    phone            = snapshot.getString("phone")            ?: "",
                    employeeId       = snapshot.getString("employeeId")       ?: "",
                    designation      = snapshot.getString("designation")      ?: "",
                    department       = snapshot.getString("department")       ?: "",
                    reportingManager = snapshot.getString("reportingManager") ?: "",
                    workLocation     = snapshot.getString("workLocation")     ?: "",
                    dateOfJoining    = snapshot.getString("dateOfJoining")    ?: "",
                    dob              = snapshot.getString("dob")              ?: ""
                )
                trySend(profile)
            } else {
                trySend(null)
            }
        }
        awaitClose { registration.remove() }
    }

    suspend fun saveDirectSale(customerName: String, customerPhone: String): Boolean {
        val uid = currentUid() ?: return false
        val docId = leadDocId(uid, customerPhone)
        return try {
            val user = auth.currentUser
            val empName = getEmployeeDisplayName(uid)
            val email = user?.email ?: ""
            val data = hashMapOf<String, Any>(
                "userId"       to uid,
                "employeeName" to empName,
                "email"        to email,
                "name"         to customerName,
                "phone"        to customerPhone.filter { it.isDigit() },
                "status"       to "Interested",
                "notes"        to "Direct Sale (No call via app)",
                "calledAt"     to System.currentTimeMillis(),
                "duration"     to 0,
                "collegeName"  to "",
                "collegeCity"  to "",
                "calledBy"     to uid,
                "salesDone"    to true,
                "updatedAt"    to FieldValue.serverTimestamp()
            )
            leadsCol.document(docId).set(data, SetOptions.merge()).await()
            salesCol.document(docId).set(data, SetOptions.merge()).await()
            Log.d(TAG, "saveDirectSale OK: $docId")
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveDirectSale error: ${e.message}")
            false
        }
    }

    fun salesFlow(): Flow<List<SaleRecord>> = callbackFlow {
        val query = salesCol
        val registration = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.e(TAG, "salesFlow error: ${error.message}")
                return@addSnapshotListener
            }
            val sales = snapshot?.documents?.mapNotNull { doc ->
                runCatching {
                    SaleRecord(
                        firestoreId  = doc.id,
                        name         = doc.getString("name")         ?: "",
                        phone        = doc.getString("phone")        ?: "",
                        status       = doc.getString("status")       ?: "Sales Done",
                        notes        = doc.getString("notes")        ?: "",
                        calledAt     = doc.getLong("calledAt")       ?: 0L,
                        duration     = (doc.getLong("duration")      ?: 0L).toInt(),
                        collegeName  = doc.getString("collegeName")  ?: "",
                        collegeCity  = doc.getString("collegeCity")  ?: "",
                        calledBy     = doc.getString("calledBy")     ?: "",
                        employeeName = doc.getString("employeeName") ?: "",
                        salesDone    = doc.getBoolean("salesDone")   ?: true
                    )
                }.getOrNull()
            } ?: emptyList()
            trySend(sales)
        }
        awaitClose { registration.remove() }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // ── WORK STATUS (Active / Inactive) ──────────────────────────────────────
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Updates the current user's work status in Firestore and sends a push
     * notification to all admin and HR users.
     *
     * @param status   "active" or "inactive"
     * @param reason   Reason for going inactive (empty string when going active)
     * @param name     Employee display name (for the notification message)
     * @param context  Android context (needed for GasNotificationSender)
     * @param inactiveSinceMs  Timestamp when employee went inactive (0 if going active)
     */
    suspend fun updateWorkStatus(
        status: String,
        reason: String,
        name: String,
        context: android.content.Context,
        inactiveSinceMs: Long = 0L
    ): Boolean {
        val uid = currentUid() ?: return false
        return try {
            val now     = System.currentTimeMillis()
            val today   = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(now))
            val timeStr = java.text.SimpleDateFormat("hh:mm a", java.util.Locale.getDefault()).format(java.util.Date(now))

            val data = mutableMapOf<String, Any>(
                "workStatus"        to status,
                "statusReason"      to reason,
                "statusChangedAt"   to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "statusChangedAtMs" to now
            )

            // ── Accumulate total inactive time per day ──────────────────────
            if (status == "active") {
                // Read current doc to get last inactive start time and today's accumulated total
                val doc = usersCol.document(uid).get().await()
                val lastInactiveMs  = doc.getLong("statusChangedAtMs") ?: 0L
                val lastStatus      = doc.getString("workStatus") ?: "active"
                val storedDate      = doc.getString("inactiveMsDate") ?: ""
                val storedTotal     = doc.getLong("totalInactiveMsToday") ?: 0L

                if (lastStatus == "inactive" && lastInactiveMs > 0L) {
                    val sessionMs  = now - lastInactiveMs
                    // Reset total if it's a new day
                    val prevTotal  = if (storedDate == today) storedTotal else 0L
                    val newTotal   = prevTotal + sessionMs

                    data["totalInactiveMsToday"] = newTotal
                    data["inactiveMsDate"]        = today
                    Log.d(TAG, "Inactive session: ${sessionMs/60_000}m, Today total: ${newTotal/60_000}m")

                    // ── Write to inactive_daily_logs (permanent history) ─────
                    val logDocId = "${uid}_$today"
                    val logRef   = db.collection("inactive_daily_logs").document(logDocId)
                    logRef.set(
                        mapOf(
                            "uid"       to uid,
                            "name"      to name,
                            "date"      to today,
                            "totalMs"   to newTotal,
                            "reason"    to reason,   // Save reason for admin history view
                            "updatedAt" to now
                        ),
                        com.google.firebase.firestore.SetOptions.merge()
                    ).addOnFailureListener { e ->
                        Log.w(TAG, "inactive_daily_logs write failed: ${e.message}")
                    }
                }
            } else if (status == "inactive") {
                data["inactiveMsDate"] = today
            }
            // ── End accumulation ────────────────────────────────────────────

            usersCol.document(uid).update(data).await()
            val rtdbData = HashMap(data)
            rtdbData["name"] = name
            FirebaseDatabase.getInstance().getReference("rtdb_workStatus").child(uid).setValue(rtdbData)
            Log.d(TAG, "updateWorkStatus OK: $status for $name")

            // Write status transition log
            val logData = mapOf(
                "employeeName" to name,
                "employeeUid"  to uid,
                "status"       to status,
                "reason"       to reason,
                "timestamp"    to now
            )
            db.collection("work_status_logs").add(logData).addOnFailureListener {
                Log.e(TAG, "Failed to write status log: ${it.message}")
            }

            // Build notification message
            val (notifTitle, notifBody) = if (status == "inactive") {
                val t = "🔴 $name — Went Inactive"
                val b = "Reason: $reason • Since $timeStr"
                t to b
            } else {
                val durationMs = if (inactiveSinceMs > 0L) now - inactiveSinceMs else 0L
                val mins = (durationMs / 60_000).toInt()
                val t = "🟢 $name — Back Active"
                val b = if (mins > 0) "Was inactive for $mins minutes" else "Is now active"
                t to b
            }

            // Send notification to all admins and HRs
            val tokens = fetchAdminAndHRTokens()
            tokens.forEach { token ->
                if (token.isNotBlank()) {
                    GasNotificationSender.sendNotification(context, token, notifTitle, notifBody)
                }
            }
            Log.d(TAG, "Status notifications sent to ${tokens.size} admin/HR token(s)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "updateWorkStatus error: ${e.message}")
            false
        }
    }

    /** Returns the current work status of the logged-in user ("active" or "inactive"). */
    suspend fun getWorkStatus(): String {
        val uid = currentUid() ?: return "active"
        return try {
            val doc = usersCol.document(uid).get().await()
            doc.getString("workStatus") ?: "active"
        } catch (e: Exception) {
            Log.e(TAG, "getWorkStatus error: ${e.message}")
            "active"
        }
    }

    /** Returns the timestamp (ms) when the user last went inactive, or 0 if active. */
    suspend fun getStatusChangedAtMs(): Long {
        val uid = currentUid() ?: return 0L
        return try {
            val doc = usersCol.document(uid).get().await()
            doc.getLong("statusChangedAtMs") ?: 0L
        } catch (e: Exception) { 0L }
    }

    /**
     * Real-time Flow of all employees' work statuses streamed via RTDB.
     * Emits a list of maps: [{uid, name, workStatus, statusReason, statusChangedAtMs}]
     * Provides instant <100ms indicators with 0 Firestore read cost.
     */
    fun observeAllEmployeeStatuses(): Flow<List<Map<String, Any?>>> = callbackFlow {
        val rtdbRef = FirebaseDatabase.getInstance().getReference("rtdb_workStatus")
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val list = mutableListOf<Map<String, Any?>>()
                snapshot.children.forEach { child ->
                    val map = child.value as? Map<*, *> ?: return@forEach
                    list.add(
                        mapOf(
                            "uid"                  to child.key,
                            "name"                 to (map["name"]?.toString() ?: "Employee"),
                            "workStatus"           to (map["workStatus"]?.toString() ?: "active"),
                            "statusReason"         to (map["statusReason"]?.toString() ?: ""),
                            "statusChangedAtMs"    to ((map["statusChangedAtMs"] as? Number)?.toLong() ?: 0L),
                            "totalInactiveMsToday" to ((map["totalInactiveMsToday"] as? Number)?.toLong() ?: 0L),
                            "inactiveMsDate"       to (map["inactiveMsDate"]?.toString() ?: "")
                        )
                    )
                }
                trySend(list)
            }
            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "observeAllEmployeeStatuses rtdb error: ${error.message}")
            }
        }
        rtdbRef.addValueEventListener(listener)
        awaitClose { rtdbRef.removeEventListener(listener) }
    }

    /**
     * Fetches last [days] days of inactive records from inactive_daily_logs.
     * Returns list sorted by date DESC then totalMs DESC (highest inactive first per day).
     * Each item: { uid, name, date, totalMs, updatedAt }
     */
    suspend fun getInactiveDailyLogs(days: Int = 7): List<Map<String, Any>> {
        return try {
            val sdf   = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            val cal   = java.util.Calendar.getInstance()
            val cutoff = cal.apply { add(java.util.Calendar.DAY_OF_YEAR, -(days - 1)) }.time
            val cutoffStr = sdf.format(cutoff)

            val snap = db.collection("inactive_daily_logs")
                .whereGreaterThanOrEqualTo("date", cutoffStr)
                .orderBy("date", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .orderBy("totalMs", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .get().await()

            snap.documents.mapNotNull { doc ->
                val uid     = doc.getString("uid")     ?: return@mapNotNull null
                val name    = doc.getString("name")    ?: return@mapNotNull null
                val date    = doc.getString("date")    ?: return@mapNotNull null
                val totalMs = doc.getLong("totalMs")   ?: 0L
                val reason  = doc.getString("reason")  ?: ""
                if (totalMs <= 0L) return@mapNotNull null
                mapOf(
                    "uid"     to uid,
                    "name"    to name,
                    "date"    to date,
                    "totalMs" to totalMs,
                    "reason"  to reason
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "getInactiveDailyLogs error: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetches last [days] days of inactive records for a SPECIFIC employee by UID.
     * Returns list sorted by date DESC — most recent first.
     * Each item: { uid, name, date, totalMs, reason }
     */
    suspend fun getInactiveDailyLogsByUid(uid: String, days: Int = 7): List<Map<String, Any>> {
        return try {
            val sdf    = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            val cal    = java.util.Calendar.getInstance()
            val cutoff = cal.apply { add(java.util.Calendar.DAY_OF_YEAR, -(days - 1)) }.time
            val cutoffStr = sdf.format(cutoff)

            val snap = db.collection("inactive_daily_logs")
                .whereEqualTo("uid", uid)
                .whereGreaterThanOrEqualTo("date", cutoffStr)
                .orderBy("date", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .get().await()

            snap.documents.mapNotNull { doc ->
                val docDate   = doc.getString("date")    ?: return@mapNotNull null
                val totalMs   = doc.getLong("totalMs")   ?: 0L
                val docReason = doc.getString("reason")  ?: ""
                val docName   = doc.getString("name")    ?: ""
                if (totalMs <= 0L) return@mapNotNull null
                mapOf(
                    "uid"     to uid,
                    "name"    to docName,
                    "date"    to docDate,
                    "totalMs" to totalMs,
                    "reason"  to docReason
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "getInactiveDailyLogsByUid error for $uid: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetches FCM tokens of all admin and HR users from the users collection.
     * Used to send targeted status-change notifications only to managers.
     */
    private suspend fun fetchAdminAndHRTokens(): List<String> {
        return try {
            val adminDocs = adminsCol.get().await()
            val adminUids = adminDocs.documents.map { it.id }.toSet()

            val hrDocs = db.collection("hrs").get().await()
            val hrUids = hrDocs.documents.map { it.id }.toSet()

            val managerUids = adminUids + hrUids

            val userDocs = usersCol.get().await()
            val tokens = mutableListOf<String>()

            userDocs.documents.forEach { doc ->
                val uid  = doc.id
                val role = doc.getString("role")?.lowercase(java.util.Locale.ROOT) ?: ""
                val isAdminOrHR = uid in managerUids || role == "admin" || role == "hr"
                if (isAdminOrHR) {
                    // Try fcmToken field first, then token field as fallback
                    val token = doc.getString("fcmToken")?.takeIf { it.isNotBlank() }
                        ?: doc.getString("token")?.takeIf { it.isNotBlank() }
                    if (!token.isNullOrBlank()) tokens.add(token)
                }
            }

            // Also directly read from admins collection for any stored tokens there
            adminDocs.documents.forEach { doc ->
                val token = doc.getString("fcmToken")?.takeIf { it.isNotBlank() }
                    ?: doc.getString("token")?.takeIf { it.isNotBlank() }
                if (!token.isNullOrBlank() && !tokens.contains(token)) tokens.add(token)
            }

            Log.d(TAG, "fetchAdminAndHRTokens: found ${tokens.size} tokens")
            tokens
        } catch (e: Exception) {
            Log.e(TAG, "fetchAdminAndHRTokens error: ${e.message}")
            emptyList()
        }
    }

    /**
     * Sends an overstay alert notification to admins if employee has been
     * inactive for more than [thresholdMinutes] minutes.
     * Call this from a periodic worker or coroutine check.
     */
    suspend fun sendOverstayAlertIfNeeded(
        context: android.content.Context,
        thresholdMinutes: Int = 45
    ) {
        val uid = currentUid() ?: return
        try {
            val doc = usersCol.document(uid).get().await()
            val workStatus = doc.getString("workStatus") ?: "active"
            if (workStatus != "inactive") return

            val sinceMs = doc.getLong("statusChangedAtMs") ?: return
            val elapsedMins = ((System.currentTimeMillis() - sinceMs) / 60_000).toInt()
            if (elapsedMins < thresholdMinutes) return

            val name   = doc.getString("name") ?: doc.getString("displayName") ?: "Employee"
            val reason = doc.getString("statusReason") ?: ""

            val title = "⚠️ $name — Still Inactive"
            val body  = "On break for $elapsedMins minutes${if (reason.isNotBlank()) " — Reason: $reason" else ""}"

            val tokens = fetchAdminAndHRTokens()
            tokens.forEach { token ->
                if (token.isNotBlank()) {
                    GasNotificationSender.sendNotification(context, token, title, body)
                }
            }
            Log.d(TAG, "Overstay alert sent: $elapsedMins min inactive")
        } catch (e: Exception) {
            Log.e(TAG, "sendOverstayAlertIfNeeded error: ${e.message}")
        }
    }
}