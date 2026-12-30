package com.adyapan.leaddialer

import android.content.Context
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.isActive
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.collect

/**
 * AdminViewModel — COST-OPTIMISED version
 *
 * Strategy:
 *  1. Load employee list from "users" collection ONCE (small — 200 docs max)
 *  2. Listen to RTDB "rtdb_leads" for per-user lead COUNTS only (free tier)
 *  3. Listen to Firestore "leads" per-user ONLY when admin clicks an employee
 *     (NOT a full-collection listener — that caused 1,00,000+ reads!)
 *  4. ExpectedSales from RTDB (free)
 *
 *  This reduces Firestore reads from ~1,00,000/day → ~200/day for admin list.
 */
class AdminViewModel : ViewModel() {

    private val db   = FirebaseFirestore.getInstance()
    private val rtdb = FirebaseDatabase.getInstance().getReference("rtdb_counters")

    private val _employees = MutableLiveData<List<EmployeeSummary>>()
    val employees: LiveData<List<EmployeeSummary>> = _employees

    private val _userProfiles = MutableLiveData<List<UserProfile>>(emptyList())
    val userProfiles: LiveData<List<UserProfile>> = _userProfiles

    data class DaySummary(
        val dateDisplay: String,
        val dateKey: String,
        var totalCalled: Int = 0,
        var connected: Int = 0,
        var sales: Int = 0
    )

    private val _dayWiseStats = MutableLiveData<List<DaySummary>>()
    val dayWiseStats: LiveData<List<DaySummary>> = _dayWiseStats

    private val _isDayHistoryLoading = MutableLiveData(false)
    val isDayHistoryLoading: LiveData<Boolean> = _isDayHistoryLoading

    private val _todayAttendance = MutableLiveData<Map<String, String>>(emptyMap())
    val todayAttendance: LiveData<Map<String, String>> = _todayAttendance

    private var firestoreSalesDocs: List<com.google.firebase.firestore.DocumentSnapshot> = emptyList()

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _error = MutableLiveData<String?>()
    val error: LiveData<String?> = _error

    // TL list — observed by fragment to populate spinner on each employee card
    private val _tlList = MutableLiveData<List<TeamLeaderManager.TeamLeader>>(emptyList())
    val tlList: LiveData<List<TeamLeaderManager.TeamLeader>> = _tlList

    // ── Completed sales across all employees ─────────────────────────────────
    private val _allSales = MutableLiveData<List<SaleRecord>>(emptyList())
    val allSales: LiveData<List<SaleRecord>> = _allSales

    // ── Today's call stats since midnight for Star Performer ─────────────────
    private val _todayStats = MutableLiveData<Map<String, TodayStats>>(emptyMap())
    val todayStats: LiveData<Map<String, TodayStats>> = _todayStats
    private var callRecordsListener: ValueEventListener? = null

    // ── Leads for a specific employee (loaded on demand) ─────────────────────
    private val _employeeLeads = MutableLiveData<List<Lead>>(emptyList())
    val employeeLeads: LiveData<List<Lead>> = _employeeLeads

    private val _leadsLoading = MutableLiveData(false)
    val leadsLoading: LiveData<Boolean> = _leadsLoading

    // ── Internal caches ───────────────────────────────────────────────────────
    // uid → employee name (loaded from users collection once)
    private var uidToName: Map<String, String> = emptyMap()

    // UIDs that are admins — excluded from employee list
    private var adminUids: Set<String> = emptySet()

    // uid → designation (loaded from users collection once)
    private var uidToDesignation: Map<String, String> = emptyMap()

    // uid → personal phone number (loaded from users collection once)
    private var uidToPhone: Map<String, String> = emptyMap()

    // uid → email (loaded from users collection once)
    private var uidToEmail: Map<String, String> = emptyMap()

    private var _isHRPortal: Boolean = false

    fun setHRPortal(enabled: Boolean) {
        _isHRPortal = enabled
        rebuildSummaries()
    }

    // uid → RTDB lead counts (updated by RTDB listener — free)
    private var rtdbCounts: Map<String, RtdbCounts> = emptyMap()

    // uid → Firestore sales count (loaded once when admin opens list)
    private var firestoreSalesCounts: Map<String, Int> = emptyMap()

    // uid → expectedSales for today (set by employee)
    private var uidToExpectedSales: Map<String, Int> = emptyMap()

    // uid → adminTarget (target set by admin per employee, stored in RTDB)
    private var uidToAdminTarget: Map<String, Int> = emptyMap()

    // uid → TL name (resolved at rebuild time from uidToTlId + tlIdToName)
    private var uidToTlName: Map<String, String> = emptyMap()

    // uid → TL id (raw — populated from Firestore users.teamLeaderId, race-condition safe)
    private var uidToTlId: Map<String, String> = emptyMap()

    // tlId → TL name (populated by RTDB teamLeaders listener)
    private var tlIdToName: Map<String, String> = emptyMap()

    // Active RTDB listeners
    private var rtdbLeadsListener    : ValueEventListener? = null
    private var expectedSalesListener: ValueEventListener? = null
    private var adminTargetsListener : ValueEventListener? = null
    private var tlAssignListener     : ValueEventListener? = null  // live TL assignment listener
    private var crmPrimary = false

    data class RtdbCounts(
        val total: Int,
        val connected: Int,
        val interested: Int,
        val pending: Int,
        val salesDone: Int
    )

    init {
        startMonitoring()
    }

    fun loadAllEmployeeData() {
        startMonitoring()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Step 1 + 2 + 3: Load users (once) + RTDB listener (free) + sales counts
    // ─────────────────────────────────────────────────────────────────────────
    @Volatile private var isMonitoringStarted = false

    private fun startMonitoring() {
        // Guard: prevent duplicate RTDB listeners if called multiple times
        if (isMonitoringStarted) return
        isMonitoringStarted = true
        _isLoading.postValue(true)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // COST FIX: Only sync users (needed for admin panel employee list).
                // Document sync removed — not needed here and was causing extra reads.
                try {
                    SupabaseSync.syncSupabaseUsersToFirestore(db)
                } catch (e: Exception) {
                    android.util.Log.e("AdminViewModel", "Supabase sync failed: ${e.message}")
                }

                // ── Step 1: Load admin UIDs to EXCLUDE from employee list ────────────
                val adminSet = mutableSetOf<String>()
                try {
                    val adminSnap = db.collection("admins").get().await()
                    for (doc in adminSnap.documents) adminSet.add(doc.id)
                } catch (e: Exception) { /* ignore */ }
                adminUids = adminSet

                // ── Step 2: Load employee names, designations, and profiles ─────────
                val nameMap = mutableMapOf<String, String>()
                val designationMap = mutableMapOf<String, String>()
                val phoneMap = mutableMapOf<String, String>()
                val emailMap = mutableMapOf<String, String>()
                val profilesList = mutableListOf<UserProfile>()
                try {
                    val usersSnap = db.collection("users").get().await()
                    for (doc in usersSnap.documents) {
                        val uid = doc.id
                        val des = doc.getString("designation") ?: ""
                        designationMap[uid] = des

                        val name = doc.getString("name")?.takeIf { it.isNotBlank() }
                            ?: doc.getString("displayName")?.takeIf { it.isNotBlank() }
                            ?: doc.getString("email")?.substringBefore("@")?.replaceFirstChar { it.uppercase() }
                            ?: continue
                        nameMap[uid] = name

                        val email = doc.getString("email") ?: ""
                        if (email.isNotBlank()) emailMap[uid] = email

                        // Store personal phone number for Call button
                        val phone = doc.getString("phone")?.takeIf { it.isNotBlank() } ?: ""
                        if (phone.isNotBlank()) phoneMap[uid] = phone

                        val profile = UserProfile(
                            uid              = uid,
                            name             = doc.getString("name") ?: name,
                            email            = email,
                            phone            = phone,
                            employeeId       = doc.getString("employeeId") ?: "",
                            designation      = des,
                            department       = doc.getString("department") ?: "",
                            reportingManager = doc.getString("reportingManager") ?: "",
                            workLocation     = doc.getString("workLocation") ?: "",
                            dateOfJoining    = doc.getString("dateOfJoining") ?: "",
                            dob              = doc.getString("dob") ?: ""
                        )
                        profilesList.add(profile)
                    }
                    uidToPhone = phoneMap
                    uidToEmail = emailMap
                    _userProfiles.postValue(profilesList)
                } catch (e: Exception) { /* fallback — names picked up from RTDB */ }

                // Fallback: attendance collection for employee names
                   // ── Step 2: Load Firestore sales counts once (only salesDone=true docs) ─
                // Cost: Only documents where salesDone=true — much smaller than full collection
                try {
                    val salesSnap = db.collection("leads")
                        .whereEqualTo("salesDone", true)
                        .get().await()
                    firestoreSalesDocs = salesSnap.documents
                    val salesMap = mutableMapOf<String, Int>()
                    for (doc in salesSnap.documents) {
                        val uid = doc.getString("userId") ?: continue
                        salesMap[uid] = (salesMap[uid] ?: 0) + 1
                    }
                    firestoreSalesCounts = salesMap
                } catch (e: Exception) {
                    // non-critical — sales counts from RTDB salesDone flag
                }

                // Run one-time migration to initialize counters from raw leads
                syncExistingLeadsToCounters()

                // ── Step 3: Today's date key for expectedSales ────────────────────────
                val todayStr = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault()).format(Date())

                // ── Step 4: RTDB listener for pre-calculated lead counts ─────────
                // RTDB path: rtdb_counters/{userId}
                val rtdbListener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val countsMap = mutableMapOf<String, RtdbCounts>()
                        snapshot.children.forEach { userNode ->
                            val uid = userNode.key ?: return@forEach
                            val total = (userNode.child("total").value as? Number)?.toInt() ?: 0
                            val connected = (userNode.child("connected").value as? Number)?.toInt() ?: 0
                            val interested = (userNode.child("interested").value as? Number)?.toInt() ?: 0
                            val pending = (userNode.child("pending").value as? Number)?.toInt() ?: 0
                            val salesDone = (userNode.child("salesDone").value as? Number)?.toInt() ?: 0
                            
                            if (total > 0) {
                                countsMap[uid] = RtdbCounts(total, connected, interested, pending, salesDone)
                            }
                        }

                        rtdbCounts = countsMap
                        uidToName  = nameMap
                        uidToEmail = emailMap
                        rebuildSummaries()
                    }
                    override fun onCancelled(error: DatabaseError) {
                        _error.postValue("RTDB error: ${error.message}")
                    }
                }
                rtdbLeadsListener = rtdbListener
                rtdb.addValueEventListener(rtdbListener)

                // ── Step 5: Expected sales listener ──────────────────────────────────
                val expectedRef = FirebaseDatabase.getInstance().getReference("expectedSales")
                val expListener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val map = mutableMapOf<String, Int>()
                        snapshot.children.forEach { userNode ->
                            val uid   = userNode.key ?: return@forEach
                            if (adminUids.contains(uid)) return@forEach   // skip admins
                            val sales = (userNode.child(todayStr).value as? Number)?.toInt() ?: 0
                            if (sales > 0) map[uid] = sales
                        }
                        uidToExpectedSales = map
                        rebuildSummaries()
                    }
                    override fun onCancelled(error: DatabaseError) { /* ignore */ }
                }
                expectedSalesListener = expListener
                expectedRef.addValueEventListener(expListener)

                // ── Step 6: Admin targets listener (RTDB: adminTargets/{uid}/target) ──
                val adminTargetsRef = FirebaseDatabase.getInstance().getReference("adminTargets")
                val adminTargetListener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val map = mutableMapOf<String, Int>()
                        snapshot.children.forEach { userNode ->
                            val uid    = userNode.key ?: return@forEach
                            val target = (userNode.child("target").value as? Number)?.toInt() ?: 0
                            if (target > 0) map[uid] = target
                        }
                        uidToAdminTarget = map
                        rebuildSummaries()
                    }
                    override fun onCancelled(error: DatabaseError) { /* ignore */ }
                }
                adminTargetsListener = adminTargetListener
                adminTargetsRef.addValueEventListener(adminTargetListener)
                // ── Today's call stats — read DIRECTLY from /dailyStats/{today} ─────────
                // Why: Employee app writes to dailyStats EVERY time a call is saved.
                // This node is tiny (1 per employee per day), requires NO index,
                // and gives INSTANT real-time updates to admin panel < 100ms after call ends.
                // No complex queries, no Firebase index needed, 100% guaranteed to work.
                val todayStatsKey = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                val dailyStatsRef = FirebaseDatabase.getInstance().getReference("dailyStats").child(todayStatsKey)

                // ── LIVE listener — fires instantly when any employee saves a call ──────
                val dsListener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        val newStats = mutableMapOf<String, TodayStats>()

                        // Each child = one employee's today summary
                        snapshot.children.forEach { userNode ->
                            val userId     = userNode.key ?: return@forEach
                            val callCount  = (userNode.child("callCount").value  as? Number)?.toInt() ?: 0
                            val callDur    = (userNode.child("callDuration").value as? Number)?.toInt() ?: 0
                            val salesCount = (userNode.child("salesCount").value  as? Number)?.toInt() ?: 0

                            if (callCount > 0) {
                                newStats[userId] = TodayStats(salesCount, callDur, callCount)
                            }
                        }

                        _todayStats.postValue(newStats)
                        android.util.Log.d("AdminVM",
                            "dailyStats LIVE update: ${newStats.size} employees, " +
                            "${newStats.values.sumOf { it.callCount }} total calls today ✅")
                    }
                    override fun onCancelled(error: DatabaseError) {
                        android.util.Log.e("AdminVM", "dailyStats listener cancelled: ${error.message}")
                    }
                }
                callRecordsListener = dsListener
                dailyStatsRef.addValueEventListener(dsListener)
                // Listener auto-fires immediately on attach — no separate initial load needed

                // ── Step 7: LIVE listener for teamLeaders + users TL assignments ──
                val tlRef   = FirebaseDatabase.getInstance().getReference("teamLeaders")

                // Keep tlIdToName in a shared mutable so both listeners can read it
                val tlIdToNameShared = mutableMapOf<String, String>()

                val tlListener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        tlIdToNameShared.clear()
                        val tlObjList = mutableListOf<TeamLeaderManager.TeamLeader>()
                        snapshot.children.forEach { node ->
                            val tlId   = node.key ?: return@forEach
                            val map    = node.value as? Map<*, *> ?: return@forEach
                            val tlName = map["name"]?.toString() ?: return@forEach
                            tlIdToNameShared[tlId] = tlName
                            tlObjList.add(TeamLeaderManager.TeamLeader(
                                id        = tlId,
                                name      = tlName,
                                sheetUrl  = map["sheetUrl"]?.toString() ?: "",
                                userId    = map["userId"]?.toString()   ?: "",
                                createdAt = (map["createdAt"] as? Number)?.toLong() ?: 0L
                            ))
                        }
                        _tlList.postValue(tlObjList.sortedBy { it.name })

                        // Update shared tlId→name cache and re-resolve all assignments
                        tlIdToName = tlIdToNameShared.toMap()
                        rebuildSummaries()
                    }
                    override fun onCancelled(error: DatabaseError) {
                        android.util.Log.e("AdminVM", "tlListener cancelled: ${error.message}")
                    }
                }
                tlAssignListener = tlListener
                tlRef.addValueEventListener(tlListener)

                // Read teamLeaderId from Firestore "users" — store raw tlId (race-condition safe)
                // TL name is resolved later at rebuildSummaries() time
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        val usersSnap = db.collection("users").get().await()
                        val userTlIdMap = mutableMapOf<String, String>()
                        usersSnap.documents.forEach { doc ->
                            val uid  = doc.id
                            val tlId = doc.getString("teamLeaderId")
                            if (!tlId.isNullOrBlank()) {
                                userTlIdMap[uid] = tlId
                            }
                        }
                        uidToTlId = userTlIdMap
                        rebuildSummaries()
                    } catch (e: Exception) {
                        android.util.Log.e("AdminVM", "Firestore usersListener error: ${e.message}")
                    }
                }

                // ── Step 8: Live listener for all completed sales (Flat Collection) ──
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        FirestoreSource.salesFlow().collect { salesList ->
                            _allSales.postValue(salesList)
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("AdminVM", "salesFlow error: ${e.message}")
                    }
                }

            } catch (e: Exception) {
                _error.postValue("Initialization failed: ${e.message}")
                _isLoading.postValue(false)
            }
        }
    }

    /** Rebuilds EmployeeSummary list from cached counts — NO extra reads */
    private suspend fun loadCrmEmployeesSnapshot(): Boolean {
        try {
            val crmEmployees = CrmApi.getAdminEmployees()
            if (crmEmployees.isEmpty()) return false

            crmPrimary = true
            uidToName = crmEmployees.associate { it.userId to it.employeeName }
            _employees.postValue(crmEmployees.sortedBy { it.employeeName.lowercase() })
            _isLoading.postValue(false)
            loadTodayAttendance(crmEmployees.map { it.userId })
            return true
        } catch (e: Exception) {
            android.util.Log.w("AdminVM", "CRM employees load failed: ${e.message}")
            return false
        }
    }

    /**
     * Day History loader — reads ONLY from /dailyStats/{date}/{uid}/callCount
     *
     * /dailyStats is written directly by the employee app in saveCallRecord()
     * so the counts are always accurate and real-time.
     *
     * We NEVER touch /callRecords (causes wrong data due to missing calledAt index).
     *
     * forceAll = false : Loads today only  (tab click)
     * forceAll = true  : Loads last 30 days (Refresh button)
     */
    fun loadDayHistory(forceAll: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            _isDayHistoryLoading.postValue(true)
            try {
                val sdfKey     = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                val sdfDisplay = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                val today      = Date()
                val calLoop    = Calendar.getInstance()

                val daysBack = if (forceAll) 29 else 0   // 30 days on Refresh
                val datesToLoad = mutableListOf<String>()
                for (i in 0..daysBack) {
                    calLoop.time = today
                    calLoop.add(Calendar.DAY_OF_YEAR, -i)
                    datesToLoad.add(sdfKey.format(calLoop.time))
                }

                val daySummaryMap = mutableMapOf<String, DaySummary>()
                val rtdbBase      = FirebaseDatabase.getInstance().getReference("dailyStats")

                for (dateKey in datesToLoad) {
                    try {
                        val parts = dateKey.split("-")
                        if (parts.size != 3) continue
                        val calDate = Calendar.getInstance().apply {
                            set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt(), 0, 0, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        val dateDisplay = sdfDisplay.format(calDate.time)

                        // Read /dailyStats/{date}  — 1 tiny read per date
                        val statsSnap = rtdbBase.child(dateKey).get().await()

                        val summary = DaySummary(dateDisplay, dateKey)
                        statsSnap.children.forEach { userNode ->
                            val calls = (userNode.child("callCount").value as? Number)?.toInt() ?: 0
                            summary.totalCalled += calls
                            // sales field exists too but user asked NOT to show it — kept in model for future
                        }

                        if (summary.totalCalled > 0) daySummaryMap[dateKey] = summary

                    } catch (e: Exception) {
                        Log.w("AdminVM", "loadDayHistory error for $dateKey: ${e.message}")
                    }
                }

                val result = daySummaryMap.values.sortedByDescending { it.dateKey }
                _dayWiseStats.postValue(result)
            } catch (e: Exception) {
                Log.e("AdminVM", "loadDayHistory fatal error: ${e.message}")
            } finally {
                _isDayHistoryLoading.postValue(false)
            }
        }
    }

    private fun syncExistingLeadsToCounters() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val countersRef = FirebaseDatabase.getInstance().getReference("rtdb_counters")
                val leadsRef    = FirebaseDatabase.getInstance().getReference("rtdb_leads")

                // COST FIX: Check if counters already exist before downloading all of rtdb_leads.
                // rtdb_counters are maintained in real-time by saveLead() / deleteLead().
                // Full recalculation from rtdb_leads is only needed when counters are missing
                // (e.g. first ever run or after a manual reset). This saves 8 MB RTDB download
                // per admin app open when counters already exist.
                val countersSnap = countersRef.get().await()
                if (countersSnap.exists() && countersSnap.childrenCount > 0) {
                    Log.d("AdminVM", "rtdb_counters already populated (${countersSnap.childrenCount} users) — skipping full rtdb_leads download ✅")
                    return@launch
                }

                val leadsSnap = leadsRef.get().await()

                if (!leadsSnap.exists()) {
                    Log.d("AdminVM", "rtdb_leads is empty — nothing to sync.")
                    return@launch
                }

                Log.d("AdminVM", "rtdb_counters missing — recalculating from rtdb_leads (first-time init)...")
                val updates = mutableMapOf<String, Any>()

                leadsSnap.children.forEach { userNode ->
                    val uid = userNode.key ?: return@forEach
                    var total     = 0
                    var connected = 0
                    var interested = 0
                    var pending   = 0

                    userNode.children.forEach { leadNode ->
                        val m = leadNode.value as? Map<*, *> ?: return@forEach
                        total++
                        val status   = m["status"]?.toString()
                        val calledAt = (m["calledAt"] as? Number)?.toLong() ?: 0L
                        val isCalled = calledAt > 0L ||
                            (status != null && status != "Pending" && status.isNotBlank())

                        if (isCalled) {
                            if (status == "Interested" || status == "Connected") connected++
                            if (status == "Interested") interested++
                        } else {
                            pending++
                        }
                    }

                    updates["$uid/total"]      = total
                    updates["$uid/connected"]  = connected
                    updates["$uid/interested"] = interested
                    updates["$uid/pending"]    = pending
                }

                if (updates.isNotEmpty()) {
                    countersRef.updateChildren(updates).await()
                    Log.d("AdminVM", "rtdb_counters refreshed: ${updates.size / 4} employees.")
                }
            } catch (e: Exception) {
                Log.e("AdminVM", "Counter refresh failed: ${e.message}")
            }
        }
    }

    private fun rebuildSummaries() {
        val allUids = (uidToName.keys + rtdbCounts.keys).toSet()

        // Resolve uid → TL name using the raw tlId map + current tlIdToName lookup
        // This is race-condition safe: works even if tlIdToName loads after uidToTlId
        val resolvedTlNames = uidToTlId.mapNotNull { (uid, tlId) ->
            val name = tlIdToName[tlId]
            if (!name.isNullOrBlank()) uid to name else null
        }.toMap()
        uidToTlName = resolvedTlNames

        val summaries = allUids.mapNotNull { uid ->
            if (adminUids.contains(uid)) {
                val des = uidToDesignation[uid] ?: ""
                val isHrUser = des.contains("HR", ignoreCase = true)
                if (_isHRPortal || !isHrUser) {
                    return@mapNotNull null
                }
            }

            // Also exclude if designation is Admin
            val des = uidToDesignation[uid] ?: ""
            if (des.equals("Admin", ignoreCase = true)) {
                return@mapNotNull null
            }

            val name = uidToName[uid] ?: return@mapNotNull null
            val rtdb = rtdbCounts[uid] ?: RtdbCounts(0, 0, 0, 0, 0)
            val totalSales = maxOf(rtdb.salesDone, firestoreSalesCounts[uid] ?: 0)
            EmployeeSummary(
                employeeName  = name.replaceFirstChar { it.uppercase() },
                userId        = uid,
                email         = uidToEmail[uid] ?: "",
                totalLeads    = rtdb.total,
                connected     = rtdb.connected,
                interested    = rtdb.interested,
                pending       = rtdb.pending,
                salesDone     = totalSales,
                expectedSales = uidToExpectedSales[uid] ?: 0,
                adminTarget   = uidToAdminTarget[uid]   ?: 0,
                tlName        = uidToTlName[uid]        ?: "",
                personalPhone = uidToPhone[uid]         ?: "",
                leads         = emptyList()
            )
        }.sortedByDescending { it.totalLeads }

        _employees.postValue(summaries)
        _isLoading.postValue(false)
        loadTodayAttendance(summaries.map { it.userId })
    }

    var selectedDateStr: String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    fun loadTodayAttendance(employeeIds: List<String>) {
        loadTodayAttendance(selectedDateStr, employeeIds)
    }

    fun loadTodayAttendance(dateStr: String, employeeIds: List<String>) {
        selectedDateStr = dateStr
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val crmAttendance = CrmApi.getHrAttendance(dateStr)
                if (crmAttendance.isNotEmpty()) {
                    _todayAttendance.postValue(crmAttendance)
                    return@launch
                }
            } catch (e: Exception) {
                android.util.Log.w("AdminVM", "CRM attendance load failed: ${e.message}")
            }

            val attendanceMap = mutableMapOf<String, String>()
            try {
                // ── OPTIMIZATION: 1 single CollectionGroup query instead of 200 individual reads ──
                val snap = db.collectionGroup("dates")
                    .whereEqualTo("date", dateStr)
                    .get().await()

                for (doc in snap.documents) {
                    val uid = doc.getString("userId") ?: doc.reference.parent.parent?.id ?: continue
                    val status = doc.getString("status") ?: "Present"
                    attendanceMap[uid] = status
                }
                // Default remaining employees to Absent
                for (uid in employeeIds) {
                    if (!attendanceMap.containsKey(uid)) {
                        attendanceMap[uid] = "Absent"
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("AdminVM", "CollectionGroup query failed, fallback to per-user: ${e.message}")
                // Fallback to async batch queries if collectionGroup fails
                val jobs = employeeIds.map { uid ->
                    async {
                        try {
                            val doc = db.collection("attendance").document(uid)
                                .collection("dates").document(dateStr).get().await()
                            val status = if (doc.exists()) doc.getString("status") ?: "Present" else "Absent"
                            uid to status
                        } catch (e: Exception) {
                            uid to "Absent"
                        }
                    }
                }
                jobs.awaitAll().forEach { (uid, status) -> attendanceMap[uid] = status }
            }

            _todayAttendance.postValue(attendanceMap)
        }
    }

    var currentEmployeeLeadsLimit = 50
        private set

    // ─────────────────────────────────────────────────────────────────────────
    // On-demand: Load leads for ONE employee when admin clicks (Paginated)
    // ─────────────────────────────────────────────────────────────────────────
    fun loadEmployeeLeads(userId: String, resetLimit: Boolean = true) {
        if (resetLimit) {
            currentEmployeeLeadsLimit = 50
        }
        _leadsLoading.postValue(true)
        _employeeLeads.postValue(emptyList())

        viewModelScope.launch(Dispatchers.IO) {
            val leads = mutableListOf<Lead>()

            try {
                val crmLeads = CrmApi.getAdminLeads(userId = userId, limit = currentEmployeeLeadsLimit)
                if (crmLeads.isNotEmpty() || crmPrimary) {
                    _employeeLeads.postValue(crmLeads.sortedByDescending { it.calledAt })
                    _leadsLoading.postValue(false)
                    return@launch
                }
            } catch (e: Exception) {
                android.util.Log.w("AdminVM", "CRM employee leads load failed: ${e.message}")
            }

            // 1. RTDB leads for this employee (free, paginated)
            try {
                val rtdbSnap = FirebaseDatabase.getInstance()
                    .getReference("rtdb_leads").child(userId)
                    .limitToFirst(currentEmployeeLeadsLimit)
                    .get().await()
                rtdbSnap.children.forEach { leadNode ->
                    val m = leadNode.value as? Map<*, *> ?: return@forEach
                    runCatching {
                        leads.add(Lead(
                            id          = 0,
                            name        = m["name"]?.toString()         ?: "",
                            phone       = m["phone"]?.toString()        ?: "",
                            status      = m["status"]?.toString()       ?: "Pending",
                            notes       = m["notes"]?.toString()        ?: "",
                            calledAt    = (m["calledAt"] as? Number)?.toLong() ?: 0L,
                            duration    = (m["duration"] as? Number)?.toInt()  ?: 0,
                            firestoreId = leadNode.key ?: "",
                            collegeName = m["collegeName"]?.toString()  ?: "",
                            collegeCity = m["collegeCity"]?.toString()  ?: "",
                            isHotLead   = (m["isHotLead"] as? Boolean) ?: false,
                            calledBy    = m["calledBy"]?.toString()     ?: "",
                            salesDone   = (m["salesDone"] as? Boolean) ?: false
                        ))
                    }
                }
            } catch (e: Exception) {
                // non-critical
            }

            // 2. Firestore leads for this employee (hot/interested/sales — paginated)
            try {
                val fsSnap = db.collection("leads")
                    .whereEqualTo("userId", userId)
                    .limit(currentEmployeeLeadsLimit.toLong())
                    .get().await()
                fsSnap.documents.forEach { doc ->
                    runCatching {
                        leads.add(Lead(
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
                            isHotLead   = doc.getBoolean("isHotLead") ?: false,
                            calledBy    = doc.getString("calledBy")    ?: "",
                            salesDone   = doc.getBoolean("salesDone") ?: false
                        ))
                    }
                }
            } catch (e: Exception) {
                // non-critical
            }

            // Deduplicate by phone (RTDB and Firestore may have overlaps during promotion)
            val deduplicated = leads
                .groupBy { it.phone }
                .values
                .map { group ->
                    // Prefer Firestore version (has firestoreId, more up-to-date)
                    group.firstOrNull { it.firestoreId?.contains("_") == false && it.firestoreId?.isNotBlank() == true }
                        ?: group.maxByOrNull { it.calledAt }
                        ?: group.first()
                }
                .sortedByDescending { it.calledAt }

            _employeeLeads.postValue(deduplicated)
            _leadsLoading.postValue(false)
        }
    }

    fun loadMoreEmployeeLeads(userId: String) {
        currentEmployeeLeadsLimit += 50
        loadEmployeeLeads(userId, resetLimit = false)
    }

    /**
     * Toggles the salesDone flag for a specific lead in the local LiveData.
     * Provides an instantaneous UI response when Admin toggles a checkbox.
     */
    fun updateLeadSalesDoneLocally(firestoreId: String, salesDone: Boolean) {
        val currentList = _employeeLeads.value ?: return
        val updatedList = currentList.map {
            if (it.firestoreId == firestoreId) {
                it.copy(salesDone = salesDone)
            } else {
                it
            }
        }
        _employeeLeads.postValue(updatedList)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Cleanup — MUST call before logout to prevent "permission denied" errors
    // ─────────────────────────────────────────────────────────────────────────
    fun clearAllListeners() {
        rtdbLeadsListener?.let { rtdb.removeEventListener(it) }
        rtdbLeadsListener = null

        expectedSalesListener?.let {
            FirebaseDatabase.getInstance()
                .getReference("expectedSales")
                .removeEventListener(it)
        }
        expectedSalesListener = null

        adminTargetsListener?.let {
            FirebaseDatabase.getInstance()
                .getReference("adminTargets")
                .removeEventListener(it)
        }
        adminTargetsListener = null

        tlAssignListener?.let {
            FirebaseDatabase.getInstance()
                .getReference("teamLeaders")
                .removeEventListener(it)
        }
        tlAssignListener = null

        callRecordsListener?.let {
            FirebaseDatabase.getInstance()
                .getReference("callRecords")
                .removeEventListener(it)
        }
        callRecordsListener = null
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Admin sets target for an employee (RTDB: adminTargets/{userId}/target)
    // Sends personal FCM notification to that specific employee (Android/iOS)
    // ─────────────────────────────────────────────────────────────────────────
    fun saveAdminTarget(context: Context, userId: String, target: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 1. Save to RTDB and Firestore
                FirebaseDatabase.getInstance()
                    .getReference("adminTargets")
                    .child(userId)
                    .child("target")
                    .setValue(target)
                    .await()
                try {
                    FirebaseFirestore.getInstance()
                        .collection("users")
                        .document(userId)
                        .set(mapOf("adminTarget" to target), com.google.firebase.firestore.SetOptions.merge())
                        .await()
                } catch (fe: Exception) {
                    android.util.Log.w("AdminVM", "Firestore adminTarget update warning: ${fe.message}")
                }
                android.util.Log.d("AdminVM", "saveAdminTarget OK: $userId → $target")

                // 2. Update local cached target & refresh UI
                val updatedTargetMap = uidToAdminTarget.toMutableMap()
                updatedTargetMap[userId] = target
                uidToAdminTarget = updatedTargetMap
                rebuildSummaries()

                // 3. Personal FCM Notification to this specific employee (Android + iOS tokens)
                try {
                    val db = FirebaseFirestore.getInstance()
                    val userDoc = db.collection("users").document(userId).get().await()
                    val tokens = mutableSetOf<String>()
                    userDoc.getString("fcmToken")?.takeIf { it.isNotBlank() }?.let { tokens.add(it.trim()) }
                    (userDoc.get("fcmTokens") as? List<*>)?.forEach { t ->
                        (t as? String)?.takeIf { it.isNotBlank() }?.let { tokens.add(it.trim()) }
                    }
                    for (token in tokens) {
                        GasNotificationSender.sendNotification(
                            context = context,
                            token   = token,
                            title   = "🎯 Target Assigned",
                            body    = "Admin has assigned you a target of $target leads for today."
                        )
                    }
                    android.util.Log.d("AdminVM", "Personal FCM sent to employee $userId (${tokens.size} tokens)")
                } catch (e: Exception) {
                    android.util.Log.e("AdminVM", "Failed to send FCM to $userId: ${e.message}")
                }
            } catch (e: Exception) {
                _error.postValue("Target save failed: ${e.message}")
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // Assign TL to employee — writes to RTDB + refreshes badge immediately
    // ─────────────────────────────────────────────────────────────────────────────
    fun saveTlAssignment(userId: String, tl: TeamLeaderManager.TeamLeader) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                TeamLeaderManager.assignTlToUser(userId, tl.id)
                // Update both raw ID cache and name cache immediately
                val updatedId = uidToTlId.toMutableMap()
                updatedId[userId] = tl.id
                uidToTlId = updatedId
                rebuildSummaries()
                android.util.Log.d("AdminVM", "saveTlAssignment OK: $userId → ${tl.name}")
            } catch (e: Exception) {
                _error.postValue("TL assign failed: ${e.message}")
            }
        }
    }

    fun removeTlAssignment(userId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                TeamLeaderManager.unassignTlFromUser(userId)
                val updatedId = uidToTlId.toMutableMap()
                updatedId.remove(userId)
                uidToTlId = updatedId
                rebuildSummaries()
                android.util.Log.d("AdminVM", "removeTlAssignment OK: $userId")
            } catch (e: Exception) {
                _error.postValue("TL remove failed: ${e.message}")
            }
        }
    }

    // ── Monthly Attendance Report State ──────────────────────────────────────
    data class MonthlyRecord(
        val date: String,          // dd-MM-yyyy
        val punchIn: String,
        val punchOut: String,
        val status: String,
        val lateReason: String,
        val totalCalls: Int,
        val documentUrl: String,   // Selfie URL
        val leaveApproved: Boolean, // True if approved leave existed for this date
        val leaveType: String      // e.g. "Casual Leave" or "Sick Leave"
    )

    data class EmployeeMonthlyReport(
        val uid: String,
        val employeeName: String,
        val employeeEmail: String,
        val absents: List<MonthlyRecord>,
        val halfDays: List<MonthlyRecord>
    )

    private val _monthlyReport = MutableLiveData<List<EmployeeMonthlyReport>>(emptyList())
    val monthlyReport: LiveData<List<EmployeeMonthlyReport>> = _monthlyReport

    private val _isMonthlyLoading = MutableLiveData(false)
    val isMonthlyLoading: LiveData<Boolean> = _isMonthlyLoading

    /**
     * Loads the monthly attendance report by fetching all logs for the selected month (yyyy-MM)
     * and matching them against approved leave requests.
     *
     * @param monthKey Format "yyyy-MM" (e.g. "2026-07")
     */
    fun loadMonthlyReport(monthKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _isMonthlyLoading.postValue(true)
            try {
                // 1. Fetch all users once
                val usersSnap = db.collection("users").get().await()
                val activeEmployees = usersSnap.documents.mapNotNull { doc ->
                    val role = doc.getString("role") ?: ""
                    val isUserAdmin = role.equals("admin", ignoreCase = true)
                    if (isUserAdmin) null
                    else Pair(doc.id, doc.getString("name") ?: "Employee")
                }

                // Parse selected month
                val sdfInput = SimpleDateFormat("yyyy-MM", Locale.getDefault())
                val monthDate = sdfInput.parse(monthKey) ?: Date()
                val cal = Calendar.getInstance().apply { time = monthDate }
                val targetYear = cal.get(Calendar.YEAR)
                val targetMonth = cal.get(Calendar.MONTH) // 0-indexed

                // 2. Fetch approved leaves once
                val leavesSnap = db.collection("leaveRequests")
                    .whereEqualTo("status", "Approved")
                    .get().await()
                
                data class ApprovedLeaveItem(val uid: String, val fromDate: String, val toDate: String, val type: String)
                val approvedLeaves = leavesSnap.documents.mapNotNull { doc ->
                    val leaveUid  = doc.getString("uid") ?: ""
                    val fromDate  = doc.getString("fromDate") ?: ""
                    val toDate    = doc.getString("toDate") ?: ""
                    val leaveType = doc.getString("leaveType") ?: "Leave"
                    if (leaveUid.isNotBlank()) ApprovedLeaveItem(leaveUid, fromDate, toDate, leaveType) else null
                }

                // Helper to check if a date (dd-MM-yyyy) has an approved leave
                val sdfCheck = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault())
                val sdfSlash = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
                fun hasApprovedLeave(uid: String, dateStr: String): Pair<Boolean, String> {
                    val targetDate = try { sdfCheck.parse(dateStr) } catch (_: Exception) { null } ?: return false to ""
                    for (leave in approvedLeaves) {
                        if (leave.uid != uid) continue
                        val start = try { sdfSlash.parse(leave.fromDate) } catch (_: Exception) { null }
                        val end   = try { sdfSlash.parse(leave.toDate) } catch (_: Exception) { null }
                        if (start != null && end != null) {
                            if (!targetDate.before(start) && !targetDate.after(end)) {
                                return true to leave.type
                            }
                        }
                    }
                    return false to ""
                }

                // 3. For each active employee, fetch their '/attendance/{userId}/dates' sub-collection
                val attendMap = mutableMapOf<String, MutableList<MonthlyRecord>>() // uid -> logs

                // Execute concurrent sub-collection queries for efficiency
                val jobs = activeEmployees.map { (empUid, _) ->
                    async {
                        try {
                            val datesSnap = db.collection("attendance")
                                .document(empUid)
                                .collection("dates")
                                .get().await()

                            val records = mutableListOf<MonthlyRecord>()
                            val sdfDash    = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault())
                            val sdfIso     = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                            val sdfSlashFmt= SimpleDateFormat("dd/MM/yyyy",  Locale.getDefault())

                            for (doc in datesSnap.documents) {
                                val rawId = doc.id // Could be dd-MM-yyyy, yyyy-MM-dd, or dd/MM/yyyy
                                // Normalise to dd-MM-yyyy for internal calendar matching
                                val cleanDateKey: String
                                val dateObj: Date?
                                when {
                                    rawId.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) -> {
                                        // yyyy-MM-dd (from selfie attendance system)
                                        dateObj      = try { sdfIso.parse(rawId) } catch (_: Exception) { null }
                                        cleanDateKey = if (dateObj != null) sdfDash.format(dateObj) else rawId
                                    }
                                    rawId.matches(Regex("\\d{2}/\\d{2}/\\d{4}")) -> {
                                        // dd/MM/yyyy
                                        dateObj      = try { sdfSlashFmt.parse(rawId) } catch (_: Exception) { null }
                                        cleanDateKey = if (dateObj != null) sdfDash.format(dateObj) else rawId
                                    }
                                    else -> {
                                        // dd-MM-yyyy (already correct)
                                        val cleaned  = rawId.replace("/", "-")
                                        dateObj      = try { sdfDash.parse(cleaned) } catch (_: Exception) { null }
                                        cleanDateKey = cleaned
                                    }
                                }
                                if (dateObj == null) continue

                                val checkCal = Calendar.getInstance().apply { time = dateObj }
                                if (checkCal.get(Calendar.YEAR) == targetYear && checkCal.get(Calendar.MONTH) == targetMonth) {
                                    val punchIn    = doc.getString("checkIn") ?: doc.getString("punchInTime") ?: ""
                                    val punchOut   = doc.getString("checkOut") ?: doc.getString("punchOutTime") ?: ""
                                    val status     = doc.getString("status") ?: ""
                                    val lateReason = doc.getString("lateReason") ?: ""
                                    val totalCalls = (doc.getLong("totalCalls") ?: 0L).toInt()
                                    val docUrl     = doc.getString("checkInSelfie") ?: doc.getString("documentUrl") ?: ""

                                    val (leaveApproved, leaveType) = hasApprovedLeave(empUid, cleanDateKey)

                                    records.add(
                                        MonthlyRecord(
                                            date = cleanDateKey,
                                            punchIn = punchIn,
                                            punchOut = punchOut,
                                            status = status,
                                            lateReason = lateReason,
                                            totalCalls = totalCalls,
                                            documentUrl = docUrl,
                                            leaveApproved = leaveApproved,
                                            leaveType = leaveType
                                        )
                                    )
                                }
                            }
                            if (records.isNotEmpty()) {
                                synchronized(attendMap) {
                                    attendMap[empUid] = records
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("AdminVM", "Failed to fetch attendance for $empUid: ${e.message}")
                        }
                    }
                }
                jobs.awaitAll()
                // Load individual weekly off days per employee (defaults to Tuesday if unset)
                val weeklyOffMap = mutableMapOf<String, Set<Int>>()
                try {
                    val userSnap = db.collection("users").get().await()
                    for (doc in userSnap.documents) {
                        weeklyOffMap[doc.id] = WeeklyOffManager.daysFromDocument(doc)
                    }
                } catch (e: Exception) {
                    Log.w("AdminVM", "Failed to load weeklyOffDays map: ${e.message}")
                }

                // Calculate calendar days in the month (excluding future days if in current month)
                val calendarDays = mutableListOf<Pair<String, Int>>() // Pair(dateStr, dayOfWeek)
                val calRun = Calendar.getInstance().apply { time = monthDate }
                val maxDay = if (calRun.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR) &&
                                 calRun.get(Calendar.MONTH) == Calendar.getInstance().get(Calendar.MONTH)) {
                    Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
                } else {
                    calRun.getActualMaximum(Calendar.DAY_OF_MONTH)
                }

                val sdfDay = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault())
                for (day in 1..maxDay) {
                    calRun.set(Calendar.DAY_OF_MONTH, day)
                    val dateStr = sdfDay.format(calRun.time)
                    calendarDays.add(Pair(dateStr, calRun.get(Calendar.DAY_OF_WEEK)))
                }

                // Build monthly report for each active employee
                val reportList = mutableListOf<EmployeeMonthlyReport>()
                for ((empUid, empName) in activeEmployees) {
                    val logs = attendMap[empUid] ?: emptyList()
                    val logDateMap = logs.associateBy { it.date }
                    val empOffDays = weeklyOffMap[empUid] ?: WeeklyOffManager.DEFAULT_DAYS

                    val absents = mutableListOf<MonthlyRecord>()
                    val halfDays = mutableListOf<MonthlyRecord>()

                    for ((dateStr, dayOfWeek) in calendarDays) {
                        val log = logDateMap[dateStr]
                        if (log == null) {
                            // Missing attendance record -> Only mark Absent if it is NOT the employee's weekly off
                            if (dayOfWeek !in empOffDays) {
                                val (leaveApproved, leaveType) = hasApprovedLeave(empUid, dateStr)
                                absents.add(
                                    MonthlyRecord(
                                        date = dateStr,
                                        punchIn = "—",
                                        punchOut = "—",
                                        status = "Absent",
                                        lateReason = "",
                                        totalCalls = 0,
                                        documentUrl = "",
                                        leaveApproved = leaveApproved,
                                        leaveType = leaveType
                                    )
                                )
                            }
                        } else {
                            if (log.status.equals("Absent", ignoreCase = true)) {
                                absents.add(log)
                            } else if (log.status.equals("Half Day", ignoreCase = true)) {
                                halfDays.add(log)
                            }
                        }
                    }
                    // Only include in report if they have at least one absent or half-day
                    if (absents.isNotEmpty() || halfDays.isNotEmpty()) {
                        val email = usersSnap.documents.find { it.id == empUid }?.getString("email") ?: ""
                        reportList.add(
                            EmployeeMonthlyReport(
                                uid = empUid,
                                employeeName = empName,
                                employeeEmail = email,
                                absents = absents.sortedBy { it.date },
                                halfDays = halfDays.sortedBy { it.date }
                            )
                        )
                    }
                }

                _monthlyReport.postValue(reportList.sortedBy { it.employeeName })
            } catch (e: Exception) {
                Log.e("AdminVM", "loadMonthlyReport failed: ${e.message}", e)
                _error.postValue("Report load failed: ${e.message}")
            } finally {
                _isMonthlyLoading.postValue(false)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        clearAllListeners()
    }

}

// ─────────────────────────────────────────────────────────────────────────────
// AdminLeadAdapter — unchanged
// ─────────────────────────────────────────────────────────────────────────────
class AdminLeadAdapter(
    private val onSalesDoneToggle: (Lead) -> Unit = {}
) : ListAdapter<Lead, AdminLeadAdapter.VH>(DIFF) {

    private val dateFormat = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val avatar  : TextView = view.findViewById(R.id.tvAvatar)
        val name    : TextView = view.findViewById(R.id.tvName)
        val phone   : TextView = view.findViewById(R.id.tvPhone)
        val status  : TextView = view.findViewById(R.id.tvStatus)
        val callBtn : View     = view.findViewById(R.id.btnCall)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_lead, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val lead = getItem(position)
        holder.avatar.text = lead.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        holder.name.text   = lead.name
        holder.phone.text  = lead.phone

        holder.status.text = buildString {
            if (lead.salesDone) append("SOLD •")
            append(lead.status)
            if (lead.calledAt > 0) {
                append(" • ")
                append(dateFormat.format(Date(lead.calledAt)))
            }
        }

        holder.status.setTextColor(
            when {
                lead.salesDone                 -> 0xFF22C55E.toInt()
                lead.status == "Connected"     -> 0xFF22C55E.toInt()
                lead.status == "Interested"    -> 0xFF3B82F6.toInt()
                lead.status == "Not Connected" -> 0xFFEF4444.toInt()
                else                           -> 0xFF999999.toInt()
            }
        )

        holder.itemView.setBackgroundColor(
            if (lead.salesDone) 0x1A22C55E.toInt() else android.graphics.Color.TRANSPARENT
        )

        holder.callBtn.visibility = View.GONE

        holder.itemView.setOnLongClickListener {
            onSalesDoneToggle(lead)
            true
        }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<Lead>() {
            override fun areItemsTheSame(a: Lead, b: Lead) = a.phone == b.phone
            override fun areContentsTheSame(a: Lead, b: Lead) = a == b
        }
    }
}

data class TodayStats(
    val salesCount: Int,
    val callDuration: Int,
    val callCount: Int
)
