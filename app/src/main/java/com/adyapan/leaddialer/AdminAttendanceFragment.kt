package com.adyapan.leaddialer

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import android.app.DatePickerDialog
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.Date
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*

class AdminAttendanceFragment : Fragment() {

    private lateinit var viewModel: AdminViewModel

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        viewModel = ViewModelProvider(requireActivity())[AdminViewModel::class.java]

        return ComposeView(requireContext()).apply {
            setContent {
                MaterialTheme {
                    AdminAttendanceScreen(
                        viewModel = viewModel,
                        onItemClick = { emp ->
                            startActivity(
                                Intent(requireContext(), AdminEmployeeAttendanceActivity::class.java)
                                    .putExtra("uid",  emp.userId)
                                    .putExtra("name", emp.employeeName)
                            )
                        }
                    )
                }
            }
        }
    }
}

private val NunitoFamily = FontFamily(
    Font(R.font.nunito_semibold, FontWeight.SemiBold),
    Font(R.font.nunito_extrabold, FontWeight.ExtraBold)
)

@Composable
fun AdminAttendanceScreen(
    viewModel: AdminViewModel,
    onItemClick: (EmployeeSummary) -> Unit
) {
    var activeTab by remember { mutableStateOf("Daily") } // "Daily" or "Monthly"

    Column(modifier = Modifier.fillMaxSize()) {
        // Tab Selector Row
        TabSelector(
            activeTab = activeTab,
            onTabSelected = { activeTab = it }
        )

        if (activeTab == "Daily") {
            DailyInspectionView(viewModel = viewModel, onItemClick = onItemClick)
        } else {
            MonthlyReportView(viewModel = viewModel)
        }
    }
}

@Composable
fun TabSelector(
    activeTab: String,
    onTabSelected: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(Color(0xFFE2E8F0), shape = RoundedCornerShape(12.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val tabs = listOf("Daily" to "Daily Inspection", "Monthly" to "Monthly Report")
        tabs.forEach { (key, title) ->
            val isSelected = activeTab == key
            val bg = if (isSelected) Color.White else Color.Transparent
            val textCol = if (isSelected) Color(0xFFFF6A00) else Color(0xFF64748B)
            
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .clickable { onTabSelected(key) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = NunitoFamily,
                    color = textCol
                )
            }
        }
    }
}

@Composable
fun DailyInspectionView(
    viewModel: AdminViewModel,
    onItemClick: (EmployeeSummary) -> Unit
) {
    val employees by viewModel.employees.observeAsState(emptyList())
    val todayAttendance by viewModel.todayAttendance.observeAsState(emptyMap())
    val isLoading by viewModel.isLoading.observeAsState(false)

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("All") }
    
    val filteredEmployees = remember(employees, searchQuery, selectedFilter, todayAttendance) {
        var list = if (searchQuery.isBlank()) employees
        else employees.filter { it.employeeName.contains(searchQuery.trim(), ignoreCase = true) }

        if (selectedFilter != "All") {
            list = list.filter { emp ->
                val status = todayAttendance[emp.userId]
                when (selectedFilter) {
                    "Present" -> status == "Present"
                    "Late" -> status == "Late"
                    "Half Day" -> status == "Half Day"
                    "Absent" -> status == "Absent" || status == null || status.isBlank()
                    else -> true
                }
            }
        }
        list
    }

    var selectedDate by remember { mutableStateOf(viewModel.selectedDateStr) }

    LaunchedEffect(selectedDate, employees) {
        if (employees.isNotEmpty()) {
            viewModel.loadTodayAttendance(selectedDate, employees.map { it.userId })
        }
    }

    val presentCount = filteredEmployees.count { todayAttendance[it.userId] == "Present" }
    val lateCount = filteredEmployees.count { todayAttendance[it.userId] == "Late" }
    val halfDayCount = filteredEmployees.count { todayAttendance[it.userId] == "Half Day" }
    val absentCount = filteredEmployees.count {
        val status = todayAttendance[it.userId]
        status == "Absent" || status == null
    }

    val context = LocalContext.current
    val calendar = Calendar.getInstance()
    val dateParts = selectedDate.split("-")
    if (dateParts.size == 3) {
        calendar.set(Calendar.YEAR, dateParts[0].toInt())
        calendar.set(Calendar.MONTH, dateParts[1].toInt() - 1)
        calendar.set(Calendar.DAY_OF_MONTH, dateParts[2].toInt())
    }

    val datePickerDialog = DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            selectedDate = String.format(Locale.getDefault(), "%04d-%02d-%02d", year, month + 1, dayOfMonth)
        },
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH),
        calendar.get(Calendar.DAY_OF_MONTH)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFAF9F6))
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            // Screen Title Row with Date Picker
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Daily Attendance",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = NunitoFamily,
                    color = Color(0xFF1E293B),
                    modifier = Modifier.weight(1f)
                )

                // Date Selector Button
                val sdfDisplay = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                val sdfKey = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                val displayDate = try {
                    val date = sdfKey.parse(selectedDate)
                    if (date != null) sdfDisplay.format(date) else selectedDate
                } catch (e: Exception) {
                    selectedDate
                }

                Box(
                    modifier = Modifier
                        .background(Color(0xFFFF6A00).copy(alpha = 0.08f), shape = RoundedCornerShape(8.dp))
                        .border(1.dp, Color(0xFFFF6A00).copy(alpha = 0.3f), shape = RoundedCornerShape(8.dp))
                        .clickable { datePickerDialog.show() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.DateRange,
                            contentDescription = "Select Date",
                            tint = Color(0xFFFF6A00),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "$displayDate",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = NunitoFamily,
                            color = Color(0xFFFF6A00),
                            maxLines = 1
                        )
                    }
                }
            }

            // Stats Cards Row
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AttendanceStatCard(
                        title = "Present", count = presentCount, textColor = Color(0xFF10B981),
                        gradientColors = listOf(Color(0x1A10B981), Color(0x0A10B981)), borderColor = Color(0x4010B981),
                        modifier = Modifier.weight(1f), selected = selectedFilter == "Present",
                        onClick = { selectedFilter = if (selectedFilter == "Present") "All" else "Present" }
                    )
                    AttendanceStatCard(
                        title = "Late", count = lateCount, textColor = Color(0xFFEA580C),
                        gradientColors = listOf(Color(0x1AEA580C), Color(0x0AEA580C)), borderColor = Color(0x40EA580C),
                        modifier = Modifier.weight(1f), selected = selectedFilter == "Late",
                        onClick = { selectedFilter = if (selectedFilter == "Late") "All" else "Late" }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AttendanceStatCard(
                        title = "Half Day", count = halfDayCount, textColor = Color(0xFF0284C7),
                        gradientColors = listOf(Color(0x1A0284C7), Color(0x0A0284C7)), borderColor = Color(0x400284C7),
                        modifier = Modifier.weight(1f), selected = selectedFilter == "Half Day",
                        onClick = { selectedFilter = if (selectedFilter == "Half Day") "All" else "Half Day" }
                    )
                    AttendanceStatCard(
                        title = "Absent", count = absentCount, textColor = Color(0xFFEF4444),
                        gradientColors = listOf(Color(0x1AEF4444), Color(0x0AEF4444)), borderColor = Color(0x40EF4444),
                        modifier = Modifier.weight(1f), selected = selectedFilter == "Absent",
                        onClick = { selectedFilter = if (selectedFilter == "Absent") "All" else "Absent" }
                    )
                }
            }

            // Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search Employee...", fontFamily = NunitoFamily, fontSize = 15.sp) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color(0xFFFF6A00),
                    cursorColor = Color(0xFFFF6A00)
                )
            )

            // Employee List
            if (filteredEmployees.isEmpty() && !isLoading) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (searchQuery.isBlank()) "No employees found." else "No employee named \"$searchQuery\".",
                        color = Color.Gray,
                        fontSize = 15.sp,
                        fontFamily = NunitoFamily
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredEmployees, key = { it.userId }) { emp ->
                        val status = todayAttendance[emp.userId] ?: "Absent"
                        AttendanceEmployeeCard(
                            emp = emp,
                            status = status,
                            onClick = { onItemClick(emp) }
                        )
                    }
                }
            }
        }

        if (isLoading) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0x33000000)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color(0xFFFF6A00))
            }
        }
    }
}

@Composable
fun MonthlyReportView(viewModel: AdminViewModel) {
    val reportData by viewModel.monthlyReport.observeAsState(emptyList())
    val isLoading by viewModel.isMonthlyLoading.observeAsState(false)

    var selectedFilter by remember { mutableStateOf("Absent") } // "Absent" or "HalfDay"
    var selectedMonth by remember { mutableStateOf("") } // Format "yyyy-MM"

    // Set default month to current month if empty
    if (selectedMonth.isBlank()) {
        selectedMonth = SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(Date())
    }

    LaunchedEffect(selectedMonth) {
        viewModel.loadMonthlyReport(selectedMonth)
    }

    // Filtered report data
    val filteredReport = remember(reportData, selectedFilter) {
        reportData.filter { emp ->
            if (selectedFilter == "Absent") emp.absents.isNotEmpty()
            else emp.halfDays.isNotEmpty()
        }
    }

    var selectedEmployeeDetails by remember { mutableStateOf<AdminViewModel.EmployeeMonthlyReport?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFAF9F6))
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            // Month Display / Selector Button
            val displayMonth = try {
                val date = SimpleDateFormat("yyyy-MM", Locale.getDefault()).parse(selectedMonth)
                if (date != null) SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(date) else selectedMonth
            } catch (_: Exception) {
                selectedMonth
            }

            // Month Picker Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Monthly Overview",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = NunitoFamily,
                    color = Color(0xFF1E293B)
                )


                val context = LocalContext.current
                Box(
                    modifier = Modifier
                        .background(Color(0xFFFF6A00).copy(alpha = 0.08f), shape = RoundedCornerShape(8.dp))
                        .border(1.dp, Color(0xFFFF6A00).copy(alpha = 0.3f), shape = RoundedCornerShape(8.dp))
                        .clickable {
                            // Show DatePickerDialog limited to months
                            val cal = Calendar.getInstance()
                            DatePickerDialog(
                                context,
                                { _, year, month, _ ->
                                    selectedMonth = String.format(Locale.getDefault(), "%04d-%02d", year, month + 1)
                                },
                                cal.get(Calendar.YEAR),
                                cal.get(Calendar.MONTH),
                                cal.get(Calendar.DAY_OF_MONTH)
                            ).show()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = displayMonth,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = NunitoFamily,
                        color = Color(0xFFFF6A00)
                    )
                }
            }

            // Report Tab Filters: Absent & Half Day Buttons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Absent Button
                Button(
                    onClick = { selectedFilter = "Absent" },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selectedFilter == "Absent") Color(0xFFEF4444) else Color.White
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .border(
                            width = 1.dp,
                            color = if (selectedFilter == "Absent") Color.Transparent else Color(0xFFEF4444).copy(alpha = 0.3f),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Cancel,
                        contentDescription = "Absent",
                        tint = if (selectedFilter == "Absent") Color.White else Color(0xFFEF4444),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Absent View",
                        fontFamily = NunitoFamily,
                        fontWeight = FontWeight.Bold,
                        color = if (selectedFilter == "Absent") Color.White else Color(0xFF1E293B)
                    )
                }

                // Half Day Button
                Button(
                    onClick = { selectedFilter = "HalfDay" },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selectedFilter == "HalfDay") Color(0xFF0284C7) else Color.White
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .border(
                            width = 1.dp,
                            color = if (selectedFilter == "HalfDay") Color.Transparent else Color(0xFF0284C7).copy(alpha = 0.3f),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DateRange,
                        contentDescription = "Half Day",
                        tint = if (selectedFilter == "HalfDay") Color.White else Color(0xFF0284C7),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Half Day View",
                        fontFamily = NunitoFamily,
                        fontWeight = FontWeight.Bold,
                        color = if (selectedFilter == "HalfDay") Color.White else Color(0xFF1E293B)
                    )
                }
            }

            // Employee List Cards matching filters
            if (filteredReport.isEmpty() && !isLoading) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No employee logs found for $displayMonth.",
                        color = Color.Gray,
                        fontSize = 15.sp,
                        fontFamily = NunitoFamily
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredReport, key = { it.uid }) { emp ->
                        val count = if (selectedFilter == "Absent") emp.absents.size else emp.halfDays.size
                        val text = if (selectedFilter == "Absent") "$count Absents" else "$count Half Days"
                        val themeColor = if (selectedFilter == "Absent") Color(0xFFEF4444) else Color(0xFF0284C7)

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .attendanceGlassyCard(isAbsent = selectedFilter == "Absent") {
                                    selectedEmployeeDetails = emp
                                }
                                .padding(14.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Avatar Circle
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Brush.verticalGradient(listOf(themeColor, themeColor.copy(alpha = 0.7f)))),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = emp.employeeName.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                                        color = Color.White,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = NunitoFamily
                                    )
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                // Employee name & details
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = emp.employeeName,
                                        fontSize = 17.sp,
                                        fontFamily = NunitoFamily,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF1E293B)
                                    )
                                    Text(
                                        text = emp.employeeEmail,
                                        fontSize = 12.sp,
                                        fontFamily = NunitoFamily,
                                        color = Color(0xFF64748B)
                                    )
                                }

                                // Status Badge displaying count
                                Box(
                                    modifier = Modifier
                                        .background(themeColor.copy(alpha = 0.12f), shape = RoundedCornerShape(8.dp))
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = text,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = NunitoFamily,
                                        color = themeColor
                                    )
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                Text(
                                    text = "›",
                                    fontSize = 26.sp,
                                    color = Color(0xFF94A3B8),
                                    modifier = Modifier.padding(end = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Details Bottom Sheet / Dialog
        selectedEmployeeDetails?.let { emp ->
            MonthlyDetailDialog(
                emp = emp,
                filter = selectedFilter,
                onDismiss = { selectedEmployeeDetails = null }
            )
        }

        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x33000000)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color(0xFFFF6A00))
            }
        }
    }
}

@Composable
fun MonthlyDetailDialog(
    emp: AdminViewModel.EmployeeMonthlyReport,
    filter: String,
    onDismiss: () -> Unit
) {
    val list = if (filter == "Absent") emp.absents else emp.halfDays
    val title = if (filter == "Absent") "Absent Records" else "Half Day Records"
    val themeColor = if (filter == "Absent") Color(0xFFEF4444) else Color(0xFF0284C7)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = emp.employeeName,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = NunitoFamily,
                    color = Color(0xFF1E293B)
                )
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = NunitoFamily,
                    color = themeColor,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
            ) {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(list) { record ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC)),
                            border = BorderStroke(1.dp, Color(0xFFE2E8F0))
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                // Date Header
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = record.date,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = NunitoFamily,
                                        color = Color(0xFF1E293B)
                                    )

                                    // Display Leave vs Direct status
                                    if (filter == "Absent") {
                                        val badgeBg = if (record.leaveApproved) Color(0xFFD1FAE5) else Color(0xFFFEE2E2)
                                        val badgeText = if (record.leaveApproved) Color(0xFF10B981) else Color(0xFFEF4444)
                                        val statusText = if (record.leaveApproved) "Approved Leave (${record.leaveType})" else "Direct Absent"
                                        
                                        Box(
                                            modifier = Modifier
                                                .background(badgeBg, shape = RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = statusText,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = NunitoFamily,
                                                color = badgeText
                                            )
                                        }
                                    } else {
                                        // Half Day indicators
                                        Box(
                                            modifier = Modifier
                                                .background(Color(0xFFE0F2FE), shape = RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "Half Day",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = NunitoFamily,
                                                color = Color(0xFF0284C7)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                // Log timings — Selfie attendance based
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    Column {
                                        Text("Punch-In", fontSize = 11.sp, color = Color(0xFF94A3B8), fontFamily = NunitoFamily)
                                        Text(record.punchIn.ifBlank { "—" }, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF334155), fontFamily = NunitoFamily)
                                    }
                                    Column {
                                        Text("Punch-Out", fontSize = 11.sp, color = Color(0xFF94A3B8), fontFamily = NunitoFamily)
                                        Text(record.punchOut.ifBlank { "—" }, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF334155), fontFamily = NunitoFamily)
                                    }
                                    Column {
                                        Text("Selfie", fontSize = 11.sp, color = Color(0xFF94A3B8), fontFamily = NunitoFamily)
                                        val hasSelfie = record.documentUrl.isNotBlank()
                                        Box(
                                            modifier = Modifier
                                                .background(
                                                    if (hasSelfie) Color(0xFFD1FAE5) else Color(0xFFFEE2E2),
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = if (hasSelfie) "✅ Taken" else "❌ Missing",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (hasSelfie) Color(0xFF10B981) else Color(0xFFEF4444),
                                                fontFamily = NunitoFamily
                                            )
                                        }
                                    }
                                }

                                if (record.lateReason.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "Late Reason: ${record.lateReason}",
                                        fontSize = 12.sp,
                                        fontFamily = NunitoFamily,
                                        color = Color(0xFFEA580C),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFFFF6A00), fontFamily = NunitoFamily, fontWeight = FontWeight.Bold)
            }
        },
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
fun AttendanceStatCard(
    title: String,
    count: Int,
    textColor: Color,
    gradientColors: List<Color>,
    borderColor: Color,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit = {}
) {
    val finalBorderColor = if (selected) textColor else textColor.copy(alpha = 0.15f)
    val borderWidth = if (selected) 2.dp else 1.dp
    val cardBg = if (selected) textColor.copy(alpha = 0.08f) else Color.White
    
    val icon = when (title) {
        "Present" -> Icons.Default.CheckCircle
        "Late" -> Icons.Default.Schedule
        "Half Day" -> Icons.Default.DateRange
        else -> Icons.Default.Cancel
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = if (selected) 8.dp else 2.dp,
                shape = RoundedCornerShape(16.dp),
                clip = false
            )
            .background(cardBg, shape = RoundedCornerShape(16.dp))
            .border(borderWidth, finalBorderColor, shape = RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(textColor.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = textColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            
            Spacer(modifier = Modifier.width(10.dp))
            
            Column {
                Text(
                    text = count.toString(),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = NunitoFamily,
                    color = Color(0xFF1E293B)
                )
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = NunitoFamily,
                    color = Color(0xFF64748B)
                )
            }
        }
    }
}

@Composable
fun AttendanceEmployeeCard(
    emp: EmployeeSummary,
    status: String,
    onClick: () -> Unit
) {
    val isAbsent = status == "Absent"

    // Glassmorphic 3D Card effect customization for Absent state
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .attendanceGlassyCard(isAbsent = isAbsent, onClick = onClick)
            .padding(14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Avatar Circle
            val initial = emp.employeeName.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            
            // Avatar Background Brush - Red gradient for Absent, Orange gradient for others
            val avatarBrush = if (isAbsent) {
                Brush.verticalGradient(colors = listOf(Color(0xFFEF4444), Color(0xFFF87171)))
            } else {
                Brush.verticalGradient(colors = listOf(Color(0xFFFF6A00), Color(0xFFFF9E59)))
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(avatarBrush),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = initial,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = NunitoFamily
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            // Employee Name and TL Name
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = emp.employeeName,
                    fontSize = 18.sp,
                    fontFamily = NunitoFamily,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1E293B)
                )
                if (emp.tlName.isNotBlank()) {
                    Text(
                        text = "TL: ${emp.tlName}",
                        fontSize = 13.sp,
                        fontFamily = NunitoFamily,
                        color = Color(0xFF64748B)
                    )
                }
            }

            // Status Pill Badge
            AttendanceStatusBadge(status = status)

            Spacer(modifier = Modifier.width(10.dp))

            // Right arrow indicator
            Text(
                text = "›",
                fontSize = 26.sp,
                color = Color(0xFF94A3B8),
                modifier = Modifier.padding(end = 4.dp)
            )
        }
    }
}

@Composable
fun AttendanceStatusBadge(status: String) {
    val (text, textColor, bgColor) = when (status) {
        "Present" -> Triple("Present", Color(0xFF10B981), Color(0xFFD1FAE5))
        "Late" -> Triple("Late", Color(0xFFEA580C), Color(0xFFFFEDD5))
        "Half Day" -> Triple("Half Day", Color(0xFF0284C7), Color(0xFFE0F2FE))
        else -> Triple("Absent", Color(0xFFEF4444), Color(0xFFFEE2E2))
    }

    Box(
        modifier = Modifier
            .background(bgColor, shape = RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = NunitoFamily,
            color = textColor
        )
    }
}

private fun Modifier.attendanceGlassyCard(
    isAbsent: Boolean,
    onClick: () -> Unit
): Modifier = this.composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed = interactionSource.collectIsPressedAsState().value

    val translationY by animateDpAsState(
        targetValue = if (isPressed) 4.dp else 0.dp,
        animationSpec = tween(100)
    )
    val shadowElevation by animateDpAsState(
        targetValue = if (isPressed) 2.dp else 8.dp,
        animationSpec = tween(100)
    )

    // Red tint for absent, translucent milky white for present
    val backgroundColor = if (isAbsent) Color(0xFFFFECEC) else Color(0xE6FFFFFF)
    val borderColor = if (isAbsent) Color(0xFFFECACA) else Color(0x30FFFFFF)

    this
        .offset(y = translationY)
        .shadow(
            elevation = shadowElevation,
            shape = RoundedCornerShape(14.dp),
            clip = false
        )
        .background(
            color = backgroundColor,
            shape = RoundedCornerShape(14.dp)
        )
        .border(
            width = 1.dp,
            brush = if (isAbsent) Brush.verticalGradient(listOf(borderColor, borderColor)) else Brush.verticalGradient(
                colors = listOf(
                    Color(0xFFFFFFFF),        // top highlight
                    Color(0x30FFFFFF)         // bottom fade
                )
            ),
            shape = RoundedCornerShape(14.dp)
        )
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
}
