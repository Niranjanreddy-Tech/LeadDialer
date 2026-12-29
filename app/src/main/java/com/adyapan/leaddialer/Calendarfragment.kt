package com.adyapan.leaddialer

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.google.firebase.auth.FirebaseAuth
import java.text.SimpleDateFormat
import java.util.*

class CalendarFragment : Fragment() {

    private lateinit var attendanceViewModel : AttendanceViewModel
    private lateinit var callViewModel       : CallViewModel

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = ComposeView(requireContext()).apply {
        setContent {
            com.adyapan.leaddialer.ui.theme.LeadDialerTheme {
                CalendarComposeScreen(
                    attendanceViewModel = attendanceViewModel,
                    callViewModel = callViewModel
                )
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val attFactory = AttendanceViewModelFactory(requireActivity().application)
        attendanceViewModel = ViewModelProvider(requireActivity(), attFactory)[AttendanceViewModel::class.java]

        val callFactory = CallViewModelFactory(requireActivity().application)
        callViewModel   = ViewModelProvider(requireActivity(), callFactory)[CallViewModel::class.java]
    }
}

@Composable
fun CalendarComposeScreen(
    attendanceViewModel: AttendanceViewModel,
    callViewModel: CallViewModel
) {
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()) }
    val displayFmt = remember { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()) }
    val keyFormat = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()) }

    val records by attendanceViewModel.allAttendance.observeAsState(emptyList())
    val callRecords by callViewModel.allRecords.observeAsState(emptyList())

    // State
    var calendarMonth by remember {
        mutableStateOf(Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        })
    }
    var selectedDay by remember {
        mutableStateOf(Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        })
    }

    var holidayMap by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(Unit) {
        holidayMap = FirestoreSource.fetchHolidaysOnce()
    }

    // Real-time selfie attendance from attendance/{uid}/dates/{yyyy-MM-dd}
    val uid = remember { FirebaseAuth.getInstance().currentUser?.uid }
    var selfieAttendanceMap by remember { mutableStateOf(emptyMap<String, Map<String, String>>()) }

    DisposableEffect(uid) {
        if (uid == null) {
            onDispose {}
        } else {
            val reg = com.google.firebase.firestore.FirebaseFirestore.getInstance()
                .collection("attendance").document(uid).collection("dates")
                .addSnapshotListener { snap, _ ->
                    if (snap != null) {
                        val map = mutableMapOf<String, Map<String, String>>()
                        for (doc in snap.documents) {
                            val checkIn = doc.getString("checkIn") ?: ""
                            val checkOut = doc.getString("checkOut") ?: ""
                            val status = doc.getString("status") ?: "Present"
                            map[doc.id] = mapOf(
                                "status" to status,
                                "checkIn" to checkIn,
                                "checkOut" to checkOut
                            )
                        }
                        selfieAttendanceMap = map
                    }
                }
            onDispose { reg.remove() }
        }
    }

    val todayStr = remember { dateFormat.format(Date()) }
    val todayKey = remember { keyFormat.format(Date()) }
    val todayRec = records.find { it.date == todayStr }
    val todaySelfie = selfieAttendanceMap[todayKey]
    val totalPresentDays = remember(records, selfieAttendanceMap) {
        val keys = mutableSetOf<String>()
        records.forEach { rec ->
            try {
                val parsed = dateFormat.parse(rec.date)
                if (parsed != null) keys.add(keyFormat.format(parsed))
            } catch (_: Exception) {}
        }
        selfieAttendanceMap.forEach { (dateKey, info) ->
            val st = info["status"] ?: ""
            if (!st.equals("Absent", ignoreCase = true) && !st.equals("LOP", ignoreCase = true)) {
                keys.add(dateKey)
            }
        }
        keys.size
    }
    val todayCallsCount = remember(callRecords) {
        val today = dateFormat.format(Date())
        val dedupedToday = deduplicateCalendarRecords(callRecords.filter { r ->
            val cal = Calendar.getInstance().apply { timeInMillis = r.calledAt }
            dateFormat.format(cal.time) == today
        })
        dedupedToday.size
    }

    val punchInDisplay = todaySelfie?.get("checkIn")?.takeIf { it.isNotBlank() }
        ?: todayRec?.punchInTime?.takeIf { it.isNotBlank() }
    val punchInText = if (punchInDisplay != null) "Punch-In:\n$punchInDisplay" else "No Punch-In Today"

    fun isWeeklyOff(cal: Calendar): Boolean {
        return cal.get(Calendar.DAY_OF_WEEK) == Calendar.TUESDAY
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF2F2F7)) // iOS bgSecondary
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Top Stats Cards Row ──
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                TopStatsCard(
                    icon = Icons.Default.Phone,
                    backgroundColor = Color(0xFFFF5100),
                    text = "Today's Calls: $todayCallsCount"
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                TopStatsCard(
                    icon = Icons.Default.Alarm,
                    backgroundColor = Color(0xFF34C759),
                    text = punchInText
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                TopStatsCard(
                    icon = Icons.Default.DateRange,
                    backgroundColor = Color(0xFF007AFF),
                    text = "Total Days: $totalPresentDays"
                )
            }
        }

        // ── Calendar Container ──
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            border = BorderStroke(1.dp, Color.Black.copy(alpha = 0.05f))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                // Month Selector
                val monthFmt = remember { SimpleDateFormat("MMMM yyyy", Locale.getDefault()) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        val newCal = calendarMonth.clone() as Calendar
                        newCal.add(Calendar.MONTH, -1)
                        calendarMonth = newCal
                    }) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "Prev", tint = Color(0xFF6C6C70))
                    }
                    Text(
                        text = monthFmt.format(calendarMonth.time),
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = Color(0xFF1C1C1E)
                    )
                    IconButton(
                        onClick = {
                            val newCal = calendarMonth.clone() as Calendar
                            newCal.add(Calendar.MONTH, 1)
                            calendarMonth = newCal
                        },
                        enabled = calendarMonth.get(Calendar.YEAR) < Calendar.getInstance().get(Calendar.YEAR) ||
                                (calendarMonth.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR) &&
                                        calendarMonth.get(Calendar.MONTH) < Calendar.getInstance().get(Calendar.MONTH))
                    ) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "Next", tint = Color(0xFF6C6C70))
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Days Header (Sun, Mon, Tue ...)
                Row(modifier = Modifier.fillMaxWidth()) {
                    listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEach { day ->
                        Text(
                            text = day,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFAEAEB2) // AppTheme.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Calendar Grid Days
                val firstDay = (calendarMonth.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
                val startDow = firstDay.get(Calendar.DAY_OF_WEEK) - 1
                val daysInMonth = calendarMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
                val totalCells = startDow + daysInMonth
                val rows = Math.ceil(totalCells / 7.0).toInt()

                val now = Calendar.getInstance()

                for (r in 0 until rows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (c in 0 until 7) {
                            val cellIdx = r * 7 + c
                            val dayNum = cellIdx - startDow + 1

                            if (dayNum < 1 || dayNum > daysInMonth) {
                                Box(modifier = Modifier.weight(1f).height(38.dp))
                            } else {
                                val cellDate = (calendarMonth.clone() as Calendar).apply {
                                    set(Calendar.DAY_OF_MONTH, dayNum)
                                    set(Calendar.HOUR_OF_DAY, 0)
                                    set(Calendar.MINUTE, 0)
                                    set(Calendar.SECOND, 0)
                                    set(Calendar.MILLISECOND, 0)
                                }
                                val cellDateStr = dateFormat.format(cellDate.time)
                                val cellKey = keyFormat.format(cellDate.time)

                                val isCellToday = cellDateStr == todayStr
                                val isCellFuture = cellDate.after(now)
                                val isCellSelected = dateFormat.format(selectedDay.time) == cellDateStr
                                val isCellOff = isWeeklyOff(cellDate)
                                val cellHoliday = holidayMap[cellKey]
                                val cellSelfie = selfieAttendanceMap[cellKey]
                                val cellRec = records.find { it.date == cellDateStr }

                                var cellBgColor = Color.Transparent
                                var cellTextColor = Color(0xFF6C6C70)

                                when {
                                    isCellOff && !isCellFuture -> {
                                        cellBgColor = Color.Black.copy(alpha = 0.04f)
                                        cellTextColor = Color(0xFFAEAEB2)
                                    }
                                    cellHoliday != null && !isCellFuture -> {
                                        cellBgColor = Color(0xFFFF9500).copy(alpha = 0.14f)
                                        cellTextColor = Color(0xFFEA580C)
                                    }
                                    isCellFuture -> {
                                        cellBgColor = Color.Transparent
                                        cellTextColor = Color(0xFFAEAEB2)
                                    }
                                    cellSelfie != null -> {
                                        val st = cellSelfie["status"] ?: "Present"
                                        when {
                                            st.equals("Absent", ignoreCase = true) || st.equals("LOP", ignoreCase = true) -> {
                                                cellBgColor = Color(0xFFFF3B30).copy(alpha = 0.12f)
                                                cellTextColor = Color(0xFFFF3B30)
                                            }
                                            st.equals("Late", ignoreCase = true) -> {
                                                cellBgColor = Color(0xFFFF9500).copy(alpha = 0.2f)
                                                cellTextColor = Color(0xFFFF9500)
                                            }
                                            st.equals("Half Day", ignoreCase = true) -> {
                                                cellBgColor = Color(0xFF0284C7).copy(alpha = 0.18f)
                                                cellTextColor = Color(0xFF0284C7)
                                            }
                                            else -> {
                                                cellBgColor = Color(0xFF34C759).copy(alpha = 0.2f)
                                                cellTextColor = Color(0xFF34C759)
                                            }
                                        }
                                    }
                                    cellRec != null -> {
                                        if (cellRec.isLate) {
                                            cellBgColor = Color(0xFFFF9500).copy(alpha = 0.2f)
                                            cellTextColor = Color(0xFFFF9500)
                                        } else {
                                            cellBgColor = Color(0xFF34C759).copy(alpha = 0.2f)
                                            cellTextColor = Color(0xFF34C759)
                                        }
                                    }
                                    else -> { // Past absent
                                        cellBgColor = Color(0xFFFF3B30).copy(alpha = 0.08f)
                                        cellTextColor = Color(0xFFFF3B30).copy(alpha = 0.5f)
                                    }
                                }

                                if (isCellSelected) {
                                    cellBgColor = Color(0xFFFF7A00).copy(alpha = 0.3f)
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(36.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(cellBgColor)
                                        .border(
                                            width = if (isCellToday) 1.5.dp else if (isCellSelected) 1.dp else 0.dp,
                                            color = if (isCellToday || isCellSelected) Color(0xFFFF7A00) else Color.Transparent,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .clickable(enabled = !isCellFuture) {
                                            selectedDay = cellDate
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "$dayNum",
                                        fontSize = 12.sp,
                                        fontWeight = if (isCellToday) FontWeight.ExtraBold else FontWeight.Medium,
                                        color = if (isCellToday) Color(0xFFFF7A00) else cellTextColor
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Legend
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LegendDot(Color(0xFF34C759), "Present")
                    Spacer(modifier = Modifier.width(12.dp))
                    LegendDot(Color(0xFFFF9500), "Late")
                    Spacer(modifier = Modifier.width(12.dp))
                    LegendDot(Color(0xFFFF3B30), "Absent")
                    Spacer(modifier = Modifier.width(12.dp))
                    LegendDot(Color.Black.copy(alpha = 0.08f), "Day Off")
                }
            }
        }

        // ── Details Card for Selected Date ──
        val selDateStr = dateFormat.format(selectedDay.time)
        val holidayKey = keyFormat.format(selectedDay.time)
        val holidayName = holidayMap[holidayKey]

        val selSelfie = selfieAttendanceMap[holidayKey]
        val selRec = records.find { it.date == selDateStr }
        val isSelOff = isWeeklyOff(selectedDay)

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            border = BorderStroke(1.dp, Color.Black.copy(alpha = 0.05f))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = displayFmt.format(selectedDay.time),
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color(0xFF1C1C1E)
                )

                HorizontalDivider(color = Color(0xFFE5E5EA), thickness = 0.5.dp)

                if (isSelOff) {
                    InfoRow(iconText = "🗓", title = "Weekly Off", subtitle = "Tuesday Off", tintColor = Color(0xFF007AFF))
                } else if (holidayName != null) {
                    InfoRow(iconText = "🎉", title = "Holiday", subtitle = holidayName, tintColor = Color(0xFFFF9500))
                } else if (selSelfie != null) {
                    val st = selSelfie["status"] ?: "Present"
                    val checkIn = selSelfie["checkIn"] ?: ""
                    val checkOut = selSelfie["checkOut"] ?: ""
                    val statusColor = when {
                        st.equals("Absent", ignoreCase = true) || st.equals("LOP", ignoreCase = true) -> Color(0xFFFF3B30)
                        st.equals("Late", ignoreCase = true) -> Color(0xFFFF9500)
                        st.equals("Half Day", ignoreCase = true) -> Color(0xFF0284C7)
                        else -> Color(0xFF34C759)
                    }
                    if (checkIn.isNotBlank()) {
                        InfoRow(iconText = "🕒", title = "Check-In", subtitle = checkIn, tintColor = Color(0xFF34C759))
                    }
                    if (checkOut.isNotBlank()) {
                        InfoRow(iconText = "🕔", title = "Check-Out", subtitle = checkOut, tintColor = Color(0xFF007AFF))
                    }
                    InfoRow(
                        iconText = if (st.equals("Present", ignoreCase = true)) "✅" else "⏰",
                        title = "Status",
                        subtitle = st,
                        tintColor = statusColor
                    )
                } else if (selRec != null) {
                    val statusColor = if (selRec.isLate) Color(0xFFFF9500) else Color(0xFF34C759)
                    InfoRow(iconText = "🕒", title = "Punch-In", subtitle = selRec.punchInTime, tintColor = Color(0xFF34C759))
                    InfoRow(
                        iconText = if (selRec.isLate) "⏰" else "✅",
                        title = "Status",
                        subtitle = if (selRec.isLate) "Late (${selRec.lateReason})" else "Present",
                        tintColor = statusColor
                    )
                } else {
                    InfoRow(iconText = "❌", title = "No Record", subtitle = "No attendance marked", tintColor = Color(0xFFFF3B30))
                }

                // Call History List for Selected Date
                val selCal = Calendar.getInstance().apply { time = selectedDay.time }
                val rawDayCalls = callRecords.filter { r ->
                    val rCal = Calendar.getInstance().apply { timeInMillis = r.calledAt }
                    rCal.get(Calendar.YEAR) == selCal.get(Calendar.YEAR) &&
                            rCal.get(Calendar.DAY_OF_YEAR) == selCal.get(Calendar.DAY_OF_YEAR)
                }
                // Apply same 5-minute bucket deduplication as CallHistoryFragment
                val dayCalls = deduplicateCalendarRecords(rawDayCalls)
                    .sortedByDescending { it.calledAt }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Calls Made (${dayCalls.size})",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Color(0xFF1C1C1E)
                )

                if (dayCalls.isEmpty()) {
                    Text(
                        text = "No calls made on this day",
                        fontSize = 12.sp,
                        color = Color(0xFF6C6C70),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        dayCalls.forEach { record ->
                            val recordTime = SimpleDateFormat("hh:mm a", Locale.getDefault())
                                .format(Date(record.calledAt))

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFFF9F9FB), RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(text = record.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1C1C1E))
                                    Text(text = "Duration: ${CallManager.formatDuration(record.duration)}", fontSize = 11.sp, color = Color(0xFF6C6C70))
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(text = recordTime, fontSize = 11.sp, color = Color(0xFFAEAEB2))
                                    Text(
                                        text = record.status,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = when (record.status) {
                                            "Connected" -> Color(0xFF34C759)
                                            "Interested" -> Color(0xFFFF7A00)
                                            "Busy" -> Color(0xFFFF9500)
                                            else -> Color(0xFFFF3B30)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TopStatsCard(icon: androidx.compose.ui.graphics.vector.ImageVector, backgroundColor: Color, text: String) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = backgroundColor),
        modifier = Modifier
            .fillMaxWidth()
            .height(82.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = text,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = 13.sp
            )
        }
    }
}

@Composable
fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(text = label, fontSize = 10.sp, color = Color(0xFF6C6C70))
    }
}

@Composable
fun InfoRow(iconText: String, title: String, subtitle: String, tintColor: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(tintColor.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Text(text = iconText, fontSize = 16.sp)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(text = title, fontSize = 11.sp, color = Color(0xFFAEAEB2))
            Text(text = subtitle, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1C1C1E))
        }
    }
}

/**
 * Deduplicates call records using the same 5-minute bucket + last-10-digit phone key logic
 * as CallHistoryFragment. For duplicate records within a bucket, the one with the highest
 * duration (or best status) is kept — so count & list always match Call History screen.
 */
fun deduplicateCalendarRecords(records: List<CallRecord>): List<CallRecord> {
    val map = mutableMapOf<String, CallRecord>()
    for (record in records.sortedBy { it.calledAt }) {
        val cleanPhone = record.phone.filter { it.isDigit() }.takeLast(10)
        val phoneKey   = if (cleanPhone.isBlank()) record.phone else cleanPhone
        // 2-second bucket: only merges ring-start/call-end duplicates from same single call.
        // Previously 5-min bucket caused same-number calls within 5 min to merge. Fixed.
        val twoSecBucket = (record.calledAt / 2_000L) * 2_000L
        val key          = "${phoneKey}_$twoSecBucket"

        val existing = map[key]
        if (existing == null) {
            map[key] = record
        } else {
            val useNew = when {
                // Higher duration always wins — never downgrade a real call to 0s
                record.duration > existing.duration                                                 -> true
                // If existing already has real talk time, do NOT replace with 0s record
                existing.duration > 0L && record.duration == 0L                                    -> false
                // Only replace Dialed/Pending with a real outcome status (durations are equal)
                record.status != "Dialed" && record.status != "Pending" &&
                        (existing.status == "Dialed" || existing.status == "Pending")              -> true
                // Better name wins (only when everything else is equal)
                record.name.isNotBlank() && record.name != "Manual Dial" &&
                        (existing.name.isBlank() || existing.name == "Manual Dial")               -> true
                else                                                                               -> false
            }
            if (useNew) map[key] = record
        }
    }
    return map.values.toList()
}
