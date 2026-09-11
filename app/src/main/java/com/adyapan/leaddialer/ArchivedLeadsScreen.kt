package com.adyapan.leaddialer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedLeadsScreen(viewModel: AdminViewModel) {

    val employees by viewModel.employees.observeAsState(emptyList())

    var selectedEmployee         by remember { mutableStateOf<EmployeeSummary?>(null) }
    var searchQuery              by remember { mutableStateOf("") }
    var archivedLeads            by remember { mutableStateOf<List<Map<String, Any>>>(emptyList()) }
    var isLoading                by remember { mutableStateOf(false) }
    var dropdownExpanded         by remember { mutableStateOf(false) }

    val sdf = remember { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()) }

    // Load archived leads whenever employee selection changes
    LaunchedEffect(selectedEmployee) {
        val emp = selectedEmployee ?: return@LaunchedEffect
        isLoading = true
        FirebaseFirestore.getInstance()
            .collection("archived_leads")
            .whereEqualTo("userId", emp.userId)
            .orderBy("archivedAt", Query.Direction.DESCENDING)
            .limit(500)
            .get()
            .addOnSuccessListener { snap ->
                archivedLeads = snap.documents.mapNotNull { it.data }
                isLoading = false
            }
            .addOnFailureListener { isLoading = false }
    }

    val filteredLeads = remember(archivedLeads, searchQuery) {
        if (searchQuery.isBlank()) archivedLeads
        else archivedLeads.filter { lead ->
            val name  = lead["name"]?.toString()  ?: ""
            val phone = lead["phone"]?.toString() ?: ""
            name.contains(searchQuery, ignoreCase = true) || phone.contains(searchQuery)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF5F5F5))
            .padding(16.dp)
    ) {
        Text(
            text = "Archived Leads",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF1A237E),
            modifier = Modifier.padding(bottom = 12.dp)
        )

        // Employee Dropdown
        ExposedDropdownMenuBox(
            expanded = dropdownExpanded,
            onExpandedChange = { dropdownExpanded = it },
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = selectedEmployee?.employeeName ?: "Select Employee",
                onValueChange = {},
                readOnly = true,
                label = { Text("Employee") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded) },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
            ExposedDropdownMenu(
                expanded = dropdownExpanded,
                onDismissRequest = { dropdownExpanded = false }
            ) {
                employees.sortedBy { it.employeeName }.forEach { emp ->
                    DropdownMenuItem(
                        text = { Text(emp.employeeName) },
                        onClick = {
                            selectedEmployee = emp
                            archivedLeads    = emptyList()
                            searchQuery      = ""
                            dropdownExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (selectedEmployee != null) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search name / phone") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            if (!isLoading) {
                Text(
                    text = "${filteredLeads.size} archived leads found",
                    fontSize = 13.sp,
                    color = Color(0xFF616161),
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
        }

        if (isLoading) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        if (selectedEmployee == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🗂️", fontSize = 52.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Select an employee\nto view their archived leads",
                        fontSize = 15.sp,
                        color = Color(0xFF9E9E9E),
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else if (!isLoading && filteredLeads.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("✅", fontSize = 52.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "No archived leads yet",
                        fontSize = 15.sp,
                        color = Color(0xFF9E9E9E)
                    )
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filteredLeads) { lead ->
                    ArchivedLeadCard(lead = lead, sdf = sdf)
                }
            }
        }
    }
}

@Composable
private fun ArchivedLeadCard(lead: Map<String, Any>, sdf: SimpleDateFormat) {
    val name       = lead["name"]?.toString()      ?: "Unknown"
    val phone      = lead["phone"]?.toString()     ?: "—"
    val status     = lead["status"]?.toString()    ?: "—"
    val calledAt   = (lead["calledAt"]   as? Number)?.toLong() ?: 0L
    val archivedAt = (lead["archivedAt"] as? Number)?.toLong() ?: 0L

    val (statusBg, statusFg) = when (status) {
        "Interested"     -> Pair(Color(0xFFE8F5E9), Color(0xFF2E7D32))
        "Connected"      -> Pair(Color(0xFFE3F2FD), Color(0xFF1565C0))
        "Not Interested" -> Pair(Color(0xFFFFEBEE), Color(0xFFC62828))
        "Busy"           -> Pair(Color(0xFFFFF3E0), Color(0xFFE65100))
        "Wrong Number"   -> Pair(Color(0xFFEFEBE9), Color(0xFF4E342E))
        "Not Connected"  -> Pair(Color(0xFFECEFF1), Color(0xFF455A64))
        else             -> Pair(Color(0xFFF5F5F5), Color(0xFF757575))
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(phone, fontSize = 13.sp, color = Color(0xFF616161))
                Spacer(Modifier.height(4.dp))
                if (calledAt > 0L)   Text("📞 Called: ${sdf.format(Date(calledAt))}",     fontSize = 11.sp, color = Color(0xFF9E9E9E))
                if (archivedAt > 0L) Text("🗂️ Archived: ${sdf.format(Date(archivedAt))}", fontSize = 11.sp, color = Color(0xFF9E9E9E))
            }
            Surface(shape = RoundedCornerShape(8.dp), color = statusBg) {
                Text(
                    text = status,
                    color = statusFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}
