package com.adyapan.leaddialer

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class AttendanceActivity : AppCompatActivity() {

    private lateinit var btn: Button
    private lateinit var btnViewHistory: TextView
    private lateinit var status: TextView
    private lateinit var subStatus: TextView

    // Calendar views
    private lateinit var tvCalMonth: TextView
    private lateinit var btnCalPrev: ImageButton
    private lateinit var btnCalNext: ImageButton
    private lateinit var llDayHeaders: LinearLayout
    private lateinit var llCalendarGrid: LinearLayout

    private var lat = 0.0
    private var lng = 0.0

    private val office1Name = "Main Office"
    private val office1Lat  = 17.405616940380334
    private val office1Lng  = 78.4052024209847

    private val office2Name = "Sandhya Techno 1"
    private val office2Lat  = 17.421879
    private val office2Lng  = 78.384632

    private val allowedRadius = 100 // meters
    private var userWorkLocation = ""

    private var isCheckedIn = false

    // Calendar state
    private var calendarMonth = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    private var userDesignation = ""

    // Map of "yyyy-MM-dd" → attendance status
    private val attendanceMap = mutableMapOf<String, String>() // status: Present/Late/Absent
    private val checkInTimeMap = mutableMapOf<String, String>() // check-in time for status checking
    private var earliestLoadedDateKey = "" // For lazy loading previous months
    private lateinit var btnRefreshLocation: TextView

    private val deviceId: String by lazy {
        Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
    }

    // File URI for camera photo (TakePicture is reliable on all Android versions)
    private var photoUri: Uri? = null

    // Primary: CustomCameraActivity launcher
    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                processPhotoUriAndSave()
            } else if (result.resultCode == CustomCameraActivity.RESULT_FALLBACK_SYSTEM_CAMERA) {
                // Device camera hardware incompatible with CameraX — smoothly fallback to System Camera!
                android.util.Log.d("AttendanceActivity", "CustomCamera requested fallback — opening system camera")
                launchSystemCamera()
            } else {
                // User cancelled camera
                btn.isEnabled  = true
                status.text    = if (isCheckedIn) "Ready to Check-Out" else "Ready to Check-In"
                subStatus.text = "Take a selfie to mark attendance."
            }
        }

    // Secondary / Fallback: Standard Android system camera launcher
    private val systemCameraLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                processPhotoUriAndSave()
            } else {
                btn.isEnabled  = true
                status.text    = if (isCheckedIn) "Ready to Check-Out" else "Ready to Check-In"
                subStatus.text = "Take a selfie to mark attendance."
            }
        }

    private fun processPhotoUriAndSave() {
        val uri = photoUri
        if (uri != null) {
            // Show processing state immediately on main thread
            status.text    = "Saving attendance..."
            subStatus.text = "Please wait a moment."

            // Move heavy bitmap work to IO thread to prevent OOM on main thread
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val base64 = encodeUriToBase64(uri)

                    withContext(Dispatchers.Main) {
                        getNetworkTime { secureDate ->
                            if (isCheckedIn) saveCheckOut(base64, secureDate)
                            else saveCheckIn(base64, secureDate)
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        btn.isEnabled  = true
                        status.text    = "Error"
                        subStatus.text = "Photo processing failed. Please try again."
                        Toast.makeText(this@AttendanceActivity, "Photo error: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else {
            btn.isEnabled = true
            Toast.makeText(this, "Photo URI missing, please try again", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_attendance)

        btn             = findViewById(R.id.btnAttendance)
        btnViewHistory  = findViewById(R.id.btnViewHistory)
        status          = findViewById(R.id.txtStatus)
        subStatus       = findViewById(R.id.txtSubStatus)
        btnRefreshLocation = findViewById(R.id.btnRefreshLocation)

        tvCalMonth      = findViewById(R.id.tvCalMonth)
        btnCalPrev      = findViewById(R.id.btnCalPrev)
        btnCalNext      = findViewById(R.id.btnCalNext)
        llDayHeaders    = findViewById(R.id.llDayHeaders)
        llCalendarGrid  = findViewById(R.id.llCalendarGrid)

        btn.isEnabled = false

        btnRefreshLocation.setOnClickListener {
            getLocation()
        }

        btnViewHistory.setOnClickListener {
            startActivity(android.content.Intent(this, EmployeeAttendanceActivity::class.java))
        }

        // Load user designation & attendance records
        loadUserData()

        // Calendar nav with on-demand lazy load for older months
        btnCalPrev.setOnClickListener {
            calendarMonth.add(Calendar.MONTH, -1)
            renderCalendar()
            val startKey = SimpleDateFormat("yyyy-MM-01", Locale.getDefault()).format(calendarMonth.time)
            if (earliestLoadedDateKey.isNotEmpty() && startKey < earliestLoadedDateKey) {
                loadAttendanceForMonth(calendarMonth)
            }
        }
        btnCalNext.setOnClickListener {
            val now = Calendar.getInstance()
            if (calendarMonth.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
                calendarMonth.get(Calendar.MONTH) == now.get(Calendar.MONTH)) return@setOnClickListener
            calendarMonth.add(Calendar.MONTH, 1)
            renderCalendar()
            val startKey = SimpleDateFormat("yyyy-MM-01", Locale.getDefault()).format(calendarMonth.time)
            if (earliestLoadedDateKey.isNotEmpty() && startKey < earliestLoadedDateKey) {
                loadAttendanceForMonth(calendarMonth)
            }
        }

        buildDayHeaders()
        renderCalendar()
        checkPermission()
    }

    // ── Load designation + attendance history from Firestore ─────────────
    private fun loadUserData() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return

        // Designation & Work Location
        FirebaseFirestore.getInstance().collection("users").document(uid).get()
            .addOnSuccessListener { doc ->
                userDesignation  = doc.getString("designation")  ?: ""
                userWorkLocation = doc.getString("workLocation") ?: ""
                renderCalendar()
            }

        // Fast load: Query only last 90 days of attendance on app open (prevents downloading years of docs)
        val cal90 = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -90) }
        val startDateStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(cal90.time)
        earliestLoadedDateKey = startDateStr

        FirebaseFirestore.getInstance()
            .collection("attendance").document(uid).collection("dates")
            .whereGreaterThanOrEqualTo(com.google.firebase.firestore.FieldPath.documentId(), startDateStr)
            .get()
            .addOnSuccessListener { snap ->
                attendanceMap.clear()
                checkInTimeMap.clear()
                for (doc in snap.documents) {
                    val dateKey = doc.id // "yyyy-MM-dd"
                    val st = doc.getString("status") ?: "Present"
                    attendanceMap[dateKey] = st
                    val ci = doc.getString("checkIn") ?: ""
                    checkInTimeMap[dateKey] = ci
                }
                renderCalendar()
                performRetentionCleanup(uid)
            }
    }

    // ── Lazy load older month if employee navigates back to past months ──
    private fun loadAttendanceForMonth(monthCal: Calendar) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val cal = monthCal.clone() as Calendar
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val startKey = SimpleDateFormat("yyyy-MM-01", Locale.getDefault()).format(cal.time)
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val endKey = SimpleDateFormat("yyyy-MM-", Locale.getDefault()).format(cal.time) + String.format(Locale.US, "%02d", maxDay)

        FirebaseFirestore.getInstance()
            .collection("attendance").document(uid).collection("dates")
            .whereGreaterThanOrEqualTo(com.google.firebase.firestore.FieldPath.documentId(), startKey)
            .whereLessThanOrEqualTo(com.google.firebase.firestore.FieldPath.documentId(), endKey)
            .get()
            .addOnSuccessListener { snap ->
                for (doc in snap.documents) {
                    attendanceMap[doc.id] = doc.getString("status") ?: "Present"
                    checkInTimeMap[doc.id] = doc.getString("checkIn") ?: ""
                }
                if (startKey < earliestLoadedDateKey) {
                    earliestLoadedDateKey = startKey
                }
                renderCalendar()
            }
    }

    // ── Role-based weekly off ─────────────────────────────────────────────
    private fun isWeeklyOff(cal: Calendar): Boolean {
        return cal.get(Calendar.DAY_OF_WEEK) == Calendar.TUESDAY
    }

    // ── Day header row (Sun Mon … Sat) ───────────────────────────────────
    private fun buildDayHeaders() {
        val days = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        llDayHeaders.removeAllViews()
        for (d in days) {
            val tv = TextView(this).apply {
                text = d
                gravity = Gravity.CENTER
                textSize = 11f
                setTextColor(Color.parseColor("#9CA3AF"))
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            llDayHeaders.addView(tv)
        }
    }

    // ── Render calendar grid ──────────────────────────────────────────────
    private fun renderCalendar() {
        val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
        val keyFmt   = SimpleDateFormat("yyyy-MM-dd",  Locale.getDefault())
        val todayKey = keyFmt.format(Date())
        val now      = Calendar.getInstance()

        tvCalMonth.text = monthFmt.format(calendarMonth.time)

        // Disable Next if already on current month
        btnCalNext.alpha = if (
            calendarMonth.get(Calendar.YEAR)  == now.get(Calendar.YEAR) &&
            calendarMonth.get(Calendar.MONTH) == now.get(Calendar.MONTH)
        ) 0.3f else 1.0f

        val firstDay   = calendarMonth.clone() as Calendar
        firstDay.set(Calendar.DAY_OF_MONTH, 1)
        val startDow   = firstDay.get(Calendar.DAY_OF_WEEK) - 1  // 0=Sun
        val daysInMonth = calendarMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
        val totalCells  = startDow + daysInMonth
        val rows        = Math.ceil(totalCells / 7.0).toInt()

        llCalendarGrid.removeAllViews()

        for (row in 0 until rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            for (col in 0 until 7) {
                val cellIndex = row * 7 + col
                val dayNum    = cellIndex - startDow + 1

                if (dayNum < 1 || dayNum > daysInMonth) {
                    // Empty cell
                    rowLayout.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, dpToPx(38), 1f)
                    })
                    continue
                }

                val dateCal = (calendarMonth.clone() as Calendar).apply {
                    set(Calendar.DAY_OF_MONTH, dayNum)
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0);      set(Calendar.MILLISECOND, 0)
                }
                val dateKey  = keyFmt.format(dateCal.time)
                val isToday  = dateKey == todayKey
                val isFuture = dateCal.after(now)
                val isOff    = isWeeklyOff(dateCal)
                val recStatus = attendanceMap[dateKey]

                // ── Cell background & text color ───────────────────────
                val bgColor: Int
                val txtColor: Int
                when {
                    isFuture           -> { bgColor = Color.TRANSPARENT;            txtColor = Color.parseColor("#AEAEB2") }
                    recStatus == "Present" -> { bgColor = Color.parseColor("#3334C759"); txtColor = Color.parseColor("#34C759") } // 20% success green
                    recStatus == "Late"    -> { bgColor = Color.parseColor("#33FF9500"); txtColor = Color.parseColor("#FF9500") } // 20% warning amber
                    recStatus == "Half Day" -> { bgColor = Color.parseColor("#330284C7"); txtColor = Color.parseColor("#0284C7") }
                    recStatus != null      -> { bgColor = Color.parseColor("#33FF3B30"); txtColor = Color.parseColor("#FF3B30") } // 20% danger red
                    isOff && !isFuture -> { bgColor = Color.parseColor("#0A000000"); txtColor = Color.parseColor("#AEAEB2") } // 4% black
                    else -> { // Past, no record = absent
                        bgColor  = Color.parseColor("#14FF3B30"); txtColor = Color.parseColor("#80FF3B30") // 8% danger bg, 50% text
                    }
                }

                val cellBackground = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(8).toFloat()
                    setColor(bgColor)
                    if (isToday) {
                        setStroke(dpToPx(2), Color.parseColor("#FF7A00"))
                    }
                }

                val tv = TextView(this).apply {
                    text = "$dayNum"
                    gravity = Gravity.CENTER
                    textSize = 12f
                    setTextColor(if (isToday) Color.parseColor("#FF7A00") else txtColor)
                    typeface = if (isToday) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    background = cellBackground
                    setPadding(4, 8, 4, 8)
                    layoutParams = LinearLayout.LayoutParams(0, dpToPx(36), 1f).apply {
                        setMargins(3, 3, 3, 3)
                    }
                    // Click: show bottom sheet for that date
                    if (!isFuture) {
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { showDayDetail(dateCal, dateKey, isOff, recStatus) }
                    }
                }
                rowLayout.addView(tv)
            }
            llCalendarGrid.addView(rowLayout)
        }
    }

    // ── Bottom sheet: date detail ─────────────────────────────────────────
    private fun showDayDetail(
        cal: Calendar,
        dateKey: String,
        isOff: Boolean,
        recStatus: String?
    ) {
        val sheet = BottomSheetDialog(this)
        val view  = layoutInflater.inflate(R.layout.dialog_day_attendance_detail, null)
        sheet.setContentView(view)

        val displayFmt = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault())
        view.findViewById<TextView>(R.id.tvDayDetailDate).text = "${displayFmt.format(cal.time)}"

        val tvStatus    = view.findViewById<TextView>(R.id.tvDayDetailStatus)
        val tvCheckIn   = view.findViewById<TextView>(R.id.tvDayDetailCheckIn)
        val tvCheckOut  = view.findViewById<TextView>(R.id.tvDayDetailCheckOut)
        val tvWeeklyOff = view.findViewById<TextView>(R.id.tvDayDetailWeeklyOff)

        val hasRecord = attendanceMap[dateKey] != null
        if (isOff && !hasRecord) {
            tvWeeklyOff.visibility = View.VISIBLE
            tvWeeklyOff.text = "Weekly Off (Tuesday)"
            tvStatus.visibility   = View.GONE
            tvCheckIn.visibility  = View.GONE
            tvCheckOut.visibility = View.GONE
        } else {
            tvWeeklyOff.visibility = View.GONE
            // Fetch Firestore doc for this date
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            FirebaseFirestore.getInstance()
                .collection("attendance").document(uid)
                .collection("dates").document(dateKey).get()
                .addOnSuccessListener { doc ->
                    if (!doc.exists()) {
                        tvStatus.text  = "No attendance record found"
                        tvCheckIn.text = ""
                        tvCheckOut.text = ""
                    } else {
                        val st  = doc.getString("status") ?: "Present"
                        val ci  = doc.getString("checkIn") ?: "N/A"
                        val co  = doc.getString("checkOut") ?: "Not checked out"
                        val stColor = when (st) {
                            "Present" -> "#22C55E"
                            "Late"    -> "#F59E0B"
                            "Half Day" -> "#0284C7"
                            else      -> "#EF4444"
                        }
                        tvStatus.text  = "Status: $st"
                        tvStatus.setTextColor(Color.parseColor(stColor))
                        tvCheckIn.text  = "Check-In: $ci"
                        tvCheckOut.text = "Check-Out: $co"
                    }
                }
        }

        sheet.show()
    }

    // ── Permission ────────────────────────────────────────────────────────
    private fun checkPermission() {
        val locGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val camGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!locGranted || !camGranted) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Permissions Required")
                .setMessage("Adyapan CRM needs access to your Location to verify your physical presence at the office when clocking in, and access to your Camera to capture a mandatory check-in selfie for enterprise verification.\n\nPlease grant these permissions on the next screen.")
                .setCancelable(false)
                .setPositiveButton("I Understand") { _, _ ->
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA), 101
                    )
                }
                .setNegativeButton("Cancel") { dialog, _ ->
                    dialog.dismiss()
                    Toast.makeText(this, "Permissions are required to mark attendance.", Toast.LENGTH_LONG).show()
                }
                .show()
        } else {
            getLocation()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            getLocation()
        } else {
            Toast.makeText(this, "Location and Camera permissions required", Toast.LENGTH_SHORT).show()
        }
    }

    // ── Location ──────────────────────────────────────────────────────────
    private fun getLocation() {
        val fused = LocationServices.getFusedLocationProviderClient(this)
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return

        status.text    = "Fetching location..."
        subStatus.text = "Please wait a moment."
        btn.isEnabled  = false
        updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFF3E8"), Color.parseColor("#FFF0E0")))

        val cts = com.google.android.gms.tasks.CancellationTokenSource()

        // Layer 1: Fresh GPS fetch with 20-second timeout
        val timeoutJob = lifecycleScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(20_000L)
            withContext(Dispatchers.Main) {
                cts.cancel() // stop GPS fetch after 20 sec

                // Layer 2: GPS timed out → try lastLocation only if < 2 min fresh
                fused.lastLocation.addOnSuccessListener { lastLoc ->
                    val isFresh = lastLoc != null &&
                        (System.currentTimeMillis() - lastLoc.time) < 2 * 60 * 1000L

                    if (isFresh) {
                        // ✅ Recent cached location → use it as trusted fallback
                        handleLocationResult(lastLoc!!)
                    } else {
                        // ❌ No fresh location available → show clear message
                        status.text    = "GPS Signal Weak"
                        subStatus.text = "Please refresh again."
                        btn.isEnabled  = false
                        updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFF3E8"), Color.parseColor("#FFF0E0")))
                    }
                }
            }
        }

        fused.getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, cts.token)
            .addOnSuccessListener { loc ->
                timeoutJob.cancel() // GPS came in time, cancel timeout
                if (loc != null) {
                    handleLocationResult(loc) // ✅ Fresh GPS — most accurate
                } else {
                    // GPS returned null → check fresh lastLocation
                    fused.lastLocation.addOnSuccessListener { lastLoc ->
                        val isFresh = lastLoc != null &&
                            (System.currentTimeMillis() - lastLoc.time) < 2 * 60 * 1000L
                        if (isFresh) {
                            handleLocationResult(lastLoc!!)
                        } else {
                            status.text    = "GPS Signal Weak"
                            subStatus.text = "Please refresh again."
                            btn.isEnabled  = false
                            updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFF3E8"), Color.parseColor("#FFF0E0")))
                        }
                    }
                }
            }
            .addOnFailureListener {
                timeoutJob.cancel()
                status.text    = "GPS Signal Weak"
                subStatus.text = "Please refresh again."
                btn.isEnabled  = false
                updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
            }
    }


    private fun handleLocationResult(location: android.location.Location) {
        // Check for mock/fake GPS — use isMock on API 31+, isFromMockProvider on older versions
        val isMockLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            location.isMock
        } else {
            @Suppress("DEPRECATION")
            location.isFromMockProvider
        }
        if (isMockLocation) {
            status.text    = "Mock Location Detected"
            subStatus.text = "Fake GPS is not allowed."
            updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
            return
        }
        lat = location.latitude
        lng = location.longitude

        val result1 = FloatArray(1)
        Location.distanceBetween(lat, lng, office1Lat, office1Lng, result1)
        val dist1 = result1[0].toInt()

        val result2 = FloatArray(1)
        Location.distanceBetween(lat, lng, office2Lat, office2Lng, result2)
        val dist2 = result2[0].toInt()

        val normLocation = userWorkLocation.trim().lowercase()

        val isOffice1Assigned = normLocation.contains("office 1") || normLocation.contains("main")
        val isOffice2Assigned = normLocation.contains("office 2") || normLocation.contains("sandhya") || normLocation.contains("techno") || normLocation.contains("rai durg") || normLocation.contains("branch")

        when {
            // Strict Assigned Office 1
            isOffice1Assigned -> {
                if (dist1 <= allowedRadius) {
                    status.text    = "Inside $office1Name"
                    subStatus.text = "You are within ${dist1}m of your assigned office."
                    btn.isEnabled  = true
                    checkToday()
                } else if (dist2 <= allowedRadius) {
                    status.text    = "Assigned Office Mismatch"
                    subStatus.text = "You are at $office2Name, but your assigned location is $office1Name."
                    btn.isEnabled  = false
                    updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
                } else {
                    status.text    = "Outside Office"
                    subStatus.text = "You are ${dist1}m away from $office1Name."
                    btn.isEnabled  = false
                    updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
                }
            }

            // Strict Assigned Office 2
            isOffice2Assigned -> {
                if (dist2 <= allowedRadius) {
                    status.text    = "Inside $office2Name"
                    subStatus.text = "You are within ${dist2}m of your assigned office."
                    btn.isEnabled  = true
                    checkToday()
                } else if (dist1 <= allowedRadius) {
                    status.text    = "Assigned Office Mismatch"
                    subStatus.text = "You are at $office1Name, but your assigned location is $office2Name."
                    btn.isEnabled  = false
                    updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
                } else {
                    status.text    = "Outside Office"
                    subStatus.text = "You are ${dist2}m away from $office2Name."
                    btn.isEnabled  = false
                    updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
                }
            }

            // Unassigned / Open location (Allow at EITHER Office 1 OR Office 2)
            else -> {
                if (dist1 <= allowedRadius) {
                    status.text    = "Inside $office1Name"
                    subStatus.text = "You are within ${dist1}m of the office."
                    btn.isEnabled  = true
                    checkToday()
                } else if (dist2 <= allowedRadius) {
                    status.text    = "Inside $office2Name"
                    subStatus.text = "You are within ${dist2}m of the office."
                    btn.isEnabled  = true
                    checkToday()
                } else {
                    val minDistance = minOf(dist1, dist2)
                    val nearestOffice = if (dist1 < dist2) office1Name else office2Name
                    status.text    = "Outside Office"
                    subStatus.text = "You are ${minDistance}m away from $nearestOffice."
                    btn.isEnabled  = false
                    updateSelfieCardBackground(intArrayOf(Color.parseColor("#FFECEB"), Color.parseColor("#FFD1CF")))
                }
            }
        }
    }

    // ── Check today's doc + device lock ───────────────────────────────────
    private fun checkToday() {
        val user   = FirebaseAuth.getInstance().currentUser ?: return
        val userId = user.uid
        val date   = getDate()

        FirebaseFirestore.getInstance()
            .collection("daily_device_locks").document(date)
            .collection("devices").document(deviceId).get()
            .addOnSuccessListener { doc ->
                if (doc.exists() && doc.getString("userId") != userId) {
                    status.text    = "Device Locked"
                    subStatus.text = "This phone has already been used to mark attendance for another employee today."
                    btn.visibility = View.GONE
                    updateSelfieCardBackground(intArrayOf(Color.parseColor("#FEF3C7"), Color.parseColor("#FFE599")))
                    return@addOnSuccessListener
                }
                FirebaseFirestore.getInstance()
                    .collection("attendance").document(userId)
                    .collection("dates").document(date).get()
                    .addOnSuccessListener { attDoc ->
                        if (attDoc.exists()) {
                            val checkOutTime = attDoc.getString("checkOut")
                            if (!checkOutTime.isNullOrEmpty()) {
                                isCheckedIn   = false
                                btn.text      = "Attendance Completed"
                                btn.isEnabled = false
                                updateSelfieCardBackground(intArrayOf(Color.parseColor("#E8F5E9"), Color.parseColor("#C8E6C9")))
                            } else {
                                isCheckedIn   = true
                                btn.text      = "Check-Out"
                                updateSelfieCardBackground(intArrayOf(Color.parseColor("#E8F5E9"), Color.parseColor("#C8E6C9")))
                            }
                        } else {
                            isCheckedIn   = false
                            btn.text      = "Check-In"
                            updateSelfieCardBackground(intArrayOf(Color.parseColor("#E3F2FD"), Color.parseColor("#BBDEFB")))
                        }
                        setupSelfieCapture()
                    }
            }
    }

    private fun setupSelfieCapture() {
        btn.setOnClickListener {
            // Disable button immediately to prevent double-tap / double-save
            btn.isEnabled = false
            launchCamera(forceSystemCamera = false)
        }
    }

    private fun launchCamera(forceSystemCamera: Boolean = false) {
        try {
            val photoFile = File.createTempFile("selfie_${System.currentTimeMillis()}", ".jpg", cacheDir)
            photoUri = FileProvider.getUriForFile(
                this,
                "${packageName}.provider",
                photoFile
            )
            if (!forceSystemCamera) {
                val intent = android.content.Intent(this, CustomCameraActivity::class.java).apply {
                    putExtra(android.provider.MediaStore.EXTRA_OUTPUT, photoUri)
                }
                takePictureLauncher.launch(intent)
            } else {
                launchSystemCamera()
            }
        } catch (e: Exception) {
            android.util.Log.w("AttendanceActivity", "Custom camera launch failed, falling back to system camera: ${e.message}")
            launchSystemCamera()
        }
    }

    private fun launchSystemCamera() {
        try {
            if (photoUri == null) {
                val photoFile = File.createTempFile("selfie_${System.currentTimeMillis()}", ".jpg", cacheDir)
                photoUri = FileProvider.getUriForFile(
                    this,
                    "${packageName}.provider",
                    photoFile
                )
            }
            val sysIntent = android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, photoUri)
                addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            systemCameraLauncher.launch(sysIntent)
        } catch (e: Exception) {
            btn.isEnabled = true
            status.text    = "Camera Error"
            subStatus.text = "Please check camera permissions in Phone Settings."
            Toast.makeText(this, "Cannot open camera: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // Encode image file URI to Base64 (compressed & downsampled to save memory)
    private fun encodeUriToBase64(uri: Uri): String {
        // Step 1: Decode dimensions only (No memory allocation)
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        var inputStream = contentResolver.openInputStream(uri)
        BitmapFactory.decodeStream(inputStream, null, options)
        inputStream?.close()

        val origWidth = options.outWidth
        val origHeight = options.outHeight

        // Step 2: Calculate target sample size (Target max dimension ~640px for safety)
        val targetMax = 640
        var inSampleSize = 1
        if (origWidth > targetMax || origHeight > targetMax) {
            val halfWidth = origWidth / 2
            val halfHeight = origHeight / 2
            while ((halfWidth / inSampleSize) >= targetMax && (halfHeight / inSampleSize) >= targetMax) {
                inSampleSize *= 2
            }
        }

        // Step 3: Decode with target inSampleSize (Downsampled load, extreme memory saver!)
        val decodeOptions = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
        }
        inputStream = contentResolver.openInputStream(uri)
        val originalBitmap = BitmapFactory.decodeStream(inputStream, null, decodeOptions)
            ?: throw Exception("Cannot decode photo file")
        inputStream?.close()

        // Fix rotation using EXIF
        val rotatedBitmap = try {
            val exifStream = contentResolver.openInputStream(uri)
            val exif = if (exifStream != null) ExifInterface(exifStream) else null
            exifStream?.close()
            val rotation = when (exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90  -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rotation != 0f) {
                val matrix = Matrix().apply { postRotate(rotation) }
                val rotated = Bitmap.createBitmap(originalBitmap, 0, 0, originalBitmap.width, originalBitmap.height, matrix, true)
                if (rotated != originalBitmap) {
                    originalBitmap.recycle() // release memory of intermediate bitmap
                }
                rotated
            } else originalBitmap
        } catch (e: Exception) { originalBitmap }

        val base64Result = encodeBitmapToBase64(rotatedBitmap)
        if (rotatedBitmap != originalBitmap) {
            rotatedBitmap.recycle()
        }
        return base64Result
    }



    private fun encodeBitmapToBase64(bitmap: Bitmap): String {
        val maxDimension = 320
        val width = bitmap.width
        val height = bitmap.height
        
        val scaledBitmap = if (width > maxDimension || height > maxDimension) {
            val ratio = width.toFloat() / height.toFloat()
            val newWidth: Int
            val newHeight: Int
            if (width > height) {
                newWidth = maxDimension
                newHeight = (maxDimension / ratio).toInt()
            } else {
                newHeight = maxDimension
                newWidth = (maxDimension * ratio).toInt()
            }
            Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
        } else {
            bitmap
        }

        val baos = ByteArrayOutputStream()
        scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 45, baos)
        val byteArray = baos.toByteArray()
        
        if (scaledBitmap != bitmap) {
            scaledBitmap.recycle()
        }
        
        return Base64.encodeToString(byteArray, Base64.DEFAULT)
    }

    private fun performRetentionCleanup(uid: String) {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -45)
        val thresholdDateStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(cal.time)

        val db = FirebaseFirestore.getInstance()
        db.collection("attendance").document(uid).collection("dates")
            .whereLessThan(com.google.firebase.firestore.FieldPath.documentId(), thresholdDateStr)
            .get()
            .addOnSuccessListener { snap ->
                val batch = db.batch()
                var hasUpdates = false
                for (doc in snap.documents) {
                    val hasCheckInSelfie = doc.contains("checkInSelfie") && doc.get("checkInSelfie") != null
                    val hasCheckOutSelfie = doc.contains("checkOutSelfie") && doc.get("checkOutSelfie") != null
                    if (hasCheckInSelfie || hasCheckOutSelfie) {
                        val updates = hashMapOf<String, Any?>()
                        if (hasCheckInSelfie) {
                            updates["checkInSelfie"] = com.google.firebase.firestore.FieldValue.delete()
                        }
                        if (hasCheckOutSelfie) {
                            updates["checkOutSelfie"] = com.google.firebase.firestore.FieldValue.delete()
                        }
                        batch.update(doc.reference, updates)
                        hasUpdates = true
                    }
                }
                if (hasUpdates) {
                    batch.commit()
                }
            }
    }

    // ── Check-In ──────────────────────────────────────────────────────────
    private fun saveCheckIn(selfieBase64: String, secureDate: Date) {
        val user   = FirebaseAuth.getInstance().currentUser ?: return
        val userId = user.uid
        val date   = getDate(secureDate)
        val time   = getTime(secureDate)
        val statusVal = determineStatusForTime(time)
        val email  = user.email ?: ""
        val empName = if (email.contains("@")) email.substringBefore("@").replaceFirstChar { it.uppercase() } else "Employee"

        val lockData = hashMapOf("userId" to userId, "timestamp" to secureDate.time)
        val attData  = hashMapOf(
            "userId" to userId, "employeeName" to empName, "date" to date,
            "checkIn" to time, "checkOut" to null, "status" to statusVal,
            "lat" to lat, "lng" to lng, "deviceId" to deviceId, "checkInSelfie" to selfieBase64
        )

        val db    = FirebaseFirestore.getInstance()
        val batch = db.batch()
        batch.set(db.collection("daily_device_locks").document(date).collection("devices").document(deviceId), lockData)
        batch.set(db.collection("attendance").document(userId).collection("dates").document(date), attData)
        batch.commit()
            .addOnSuccessListener {
                Toast.makeText(this, "Check-In Successful", Toast.LENGTH_SHORT).show()
                btn.text      = "Check-Out"
                btn.isEnabled = true   // re-enable for checkout
                isCheckedIn   = true
                updateSelfieCardBackground(intArrayOf(Color.parseColor("#E8F5E9"), Color.parseColor("#C8E6C9")))
                // Refresh calendar
                attendanceMap[date] = statusVal
                checkInTimeMap[date] = time
                renderCalendar()
            }
            .addOnFailureListener {
                btn.isEnabled = true   // re-enable so user can retry
                Toast.makeText(this, "Failed to save attendance", Toast.LENGTH_SHORT).show()
            }
    }

    private fun getSecondsFromTimeString(timeStr: String): Int {
        if (timeStr.isBlank() || timeStr == "N/A" || timeStr == "--") return 0
        try {
            val parts = timeStr.split(":")
            if (parts.size >= 2) {
                val h = parts[0].toInt()
                val m = parts[1].toInt()
                val s = if (parts.size > 2) parts[2].toInt() else 0
                return h * 3600 + m * 60 + s
            }
        } catch (e: Exception) {
            // ignore
        }
        return 0
    }

    // ── Check-Out ─────────────────────────────────────────────────────────
    private fun saveCheckOut(selfieBase64: String, secureDate: Date) {
        val user   = FirebaseAuth.getInstance().currentUser ?: return
        val userId = user.uid
        val date   = getDate(secureDate)
        val time   = getTime(secureDate)
        val cal = Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Kolkata"))
        cal.time = secureDate
        val isEarlyLeave = cal.get(Calendar.HOUR_OF_DAY) < 20

        val checkInTimeStr = checkInTimeMap[date] ?: "11:00:00"
        val checkInSeconds = getSecondsFromTimeString(checkInTimeStr)
        val checkOutSeconds = getSecondsFromTimeString(time)
        var workedSeconds = checkOutSeconds - checkInSeconds
        if (workedSeconds < 0) {
            workedSeconds += 24 * 3600
        }

        var newStatus = attendanceMap[date] ?: "Present"
        if (isEarlyLeave) {
            if (workedSeconds < 9000) { // 2.5 hours = 9000 seconds
                newStatus = "Absent"
            } else {
                newStatus = "Half Day"
            }
        } else {
            if (workedSeconds < 9000) {
                newStatus = "Absent"
            }
        }

        val updates = mutableMapOf<String, Any?>(
            "checkOut" to time,
            "checkOutSelfie" to selfieBase64,
            "earlyLeave" to isEarlyLeave,
            "earlyLeaveTime" to if (isEarlyLeave) time else null,
            "status" to newStatus
        )

        FirebaseFirestore.getInstance()
            .collection("attendance").document(userId)
            .collection("dates").document(date)
            .update(updates)
            .addOnSuccessListener {
                attendanceMap[date] = newStatus
                updateSelfieCardBackground(intArrayOf(Color.parseColor("#E8F5E9"), Color.parseColor("#C8E6C9")))
                renderCalendar()
                val msg = if (isEarlyLeave) {
                    if (newStatus == "Absent") "Check-Out Absent (Worked < 2.5h)" else "Check-Out Early Leave (Half Day)"
                } else {
                    if (newStatus == "Absent") "Check-Out Absent (Worked < 2.5h)" else "Check-Out Successful"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                btn.isEnabled = false
                btn.text      = "Attendance Completed"
            }
            .addOnFailureListener {
                Toast.makeText(this, "Failed to save check-out", Toast.LENGTH_SHORT).show()
            }
    }

    private fun isExceptionCheckInTime(timeStr: String): Boolean {
        if (timeStr.isBlank() || timeStr == "N/A" || timeStr == "--") return false
        try {
            val parts = timeStr.split(":")
            if (parts.size >= 2) {
                val h = parts[0].toInt()
                val m = parts[1].toInt()
                val s = if (parts.size > 2) parts[2].toInt() else 0
                val totalSeconds = h * 3600 + m * 60 + s
                // 11:00:01 to 11:15:00
                // 11:00:00 is 39600 seconds
                // 11:15:00 is 40500 seconds
                return totalSeconds in 39601..40500
            }
        } catch (e: Exception) {
            // ignore
        }
        return false
    }

    private fun getExceptionCountForCurrentMonth(): Int {
        val monthPrefix = SimpleDateFormat("yyyy-MM-", Locale.getDefault()).format(Date())
        var count = 0
        for ((dateKey, timeStr) in checkInTimeMap) {
            if (dateKey.startsWith(monthPrefix)) {
                if (isExceptionCheckInTime(timeStr) && attendanceMap[dateKey] == "Present") {
                    count++
                }
            }
        }
        return count
    }

    private fun determineStatusForTime(timeStr: String): String {
        try {
            val parts = timeStr.split(":")
            if (parts.size >= 2) {
                val h = parts[0].toInt()
                val m = parts[1].toInt()
                val s = if (parts.size > 2) parts[2].toInt() else 0
                val totalSeconds = h * 3600 + m * 60 + s
                
                return when {
                    totalSeconds <= 39600 -> "Present" // Up to 11:00:00
                    totalSeconds <= 40500 -> {         // 11:00:01 to 11:15:00
                        val priorExceptions = getExceptionCountForCurrentMonth()
                        if (priorExceptions < 3) {
                            "Present" // 3 times grace exception in a month
                        } else {
                            // After 3 exceptions: up to 11:05:00 is Late, after 11:05:00 is direct Half Day
                            if (totalSeconds <= 39900) "Late" else "Half Day"
                        }
                    }
                    else -> "Half Day"                 // 11:15:01 onwards -> direct Half Day
                }
            }
        } catch (e: Exception) {
            // Fallback if parsing fails
        }
        return "Present"
    }

    private fun getStatus(): String {
        return determineStatusForTime(getTime())
    }

    private fun getDate(dateObj: Date = Date()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        return sdf.format(dateObj)
    }

    private fun getTime(dateObj: Date = Date()): String {
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        sdf.timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        return sdf.format(dateObj)
    }

    private fun getNetworkTime(callback: (Date) -> Unit) {
        // Modern AlertDialog instead of deprecated ProgressDialog
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setMessage("Verifying secure time...")
            .setCancelable(false)
            .create()
            .also { it.show() }

        // lifecycleScope instead of raw Thread — auto-cancels if Activity destroyed
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val url = java.net.URL("https://www.google.com")
                val connection = url.openConnection() as java.net.HttpURLConnection
                connection.requestMethod = "HEAD"
                connection.connectTimeout = 3000
                connection.readTimeout = 3000
                val dateHeader = connection.date
                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    if (dateHeader > 0) callback(Date(dateHeader))
                    else callback(Date())
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    callback(Date())
                }
            }
        }
    }

    private fun updateSelfieCardBackground(gradientColors: IntArray) {
        val selfieContent = findViewById<LinearLayout>(R.id.llSelfieContent) ?: return
        val drawable = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            gradientColors
        ).apply {
            cornerRadius = dpToPx(20).toFloat()
            setStroke(dpToPx(1), Color.parseColor("#14000000")) // 8% black border
        }
        selfieContent.background = drawable
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}