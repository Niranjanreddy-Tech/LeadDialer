package com.adyapan.leaddialer

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.composed
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

class DashboardFragment : Fragment() {

    private lateinit var viewModel: LeadViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val factory = LeadViewModelFactory(requireActivity().application)
        viewModel = ViewModelProvider(requireActivity(), factory)[LeadViewModel::class.java]

        return ComposeView(requireContext()).apply {
            setContent {
                com.adyapan.leaddialer.ui.theme.LeadDialerTheme {
                    DashboardScreen(viewModel = viewModel, onCardClick = { status, title ->
                        (activity as? MainActivity)?.loadFragmentWithBack(
                            FilteredLeadsFragment.newInstance(status),
                            title
                        )
                    })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (activity as? androidx.appcompat.app.AppCompatActivity)?.supportActionBar?.title = "Dashboard"
        viewModel.refreshStats()
        viewModel.loadTargets()
        // Milky-white status bar for light dashboard
        requireActivity().window.statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
        androidx.core.view.WindowInsetsControllerCompat(
            requireActivity().window, requireActivity().window.decorView
        ).isAppearanceLightStatusBars = true
    }

    override fun onPause() {
        super.onPause()
        // Restore milky-white status bar for other screens
        requireActivity().window.statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
        androidx.core.view.WindowInsetsControllerCompat(
            requireActivity().window, requireActivity().window.decorView
        ).isAppearanceLightStatusBars = true
    }
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is android.app.Activity) return context
        context = context.baseContext
    }
    return null
}

// Custom Font Family remapped to Outfit from central theme
private val PoppinsFamily = com.adyapan.leaddialer.ui.theme.OutfitFontFamily

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun DashboardScreen(
    viewModel: LeadViewModel,
    onCardClick: (status: String, title: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Announcements states
    var showAnnouncementsDialog by remember { mutableStateOf(false) }
    val announcementsList = remember { mutableStateListOf<Map<String, Any>>() }

    // Fetch announcements from Firestore
    DisposableEffect(Unit) {
        val listener = FirebaseFirestore.getInstance()
            .collection("announcements")
            .orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
            .limit(10)
            .addSnapshotListener { snap, _ ->
                if (snap != null) {
                    announcementsList.clear()
                    for (doc in snap.documents) {
                        announcementsList.add(mapOf(
                            "id" to doc.id,
                            "text" to (doc.getString("text") ?: ""),
                            "createdAt" to (doc.getLong("createdAt") ?: 0L)
                        ))
                    }
                }
            }
        onDispose {
            listener.remove()
        }
    }

    // ── LiveData Observers ──
    val totalLeads by viewModel.totalLeads.observeAsState(0)
    val totalPending by viewModel.totalPending.observeAsState(0)
    val totalConnected by viewModel.totalConnected.observeAsState(0)
    val totalCalled by viewModel.totalCalled.observeAsState(0)
    val allLeads by viewModel.allLeads.observeAsState(emptyList())

    // Calculated stats
    val busyCount = allLeads.count { it.status == "Busy" }
    val salesCount = allLeads.count { it.salesDone }

    // Greeting setup
    val greeting = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when (hour) {
            in 0..11 -> "Good Morning,"
            in 12..16 -> "Good Afternoon,"
            in 17..20 -> "Good Evening,"
            else -> "Good Night,"
        }
    }

    val uid = FirebaseAuth.getInstance().currentUser?.uid

    val displayName = remember(uid) {
        val email = FirebaseAuth.getInstance().currentUser?.email ?: "user@gmail.com"
        val namePart = email.substringBefore("@")
        val cleanName = namePart.replace(Regex("[^a-zA-Z]"), "").lowercase()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        if (cleanName.isNotEmpty()) cleanName else "User"
    }

    // ── Work Status State ───────────────────────────────────────────
    var workStatus by remember { mutableStateOf("active") }          // "active" | "inactive"
    var inactiveSinceMs by remember { mutableStateOf(0L) }
    var showInactiveDialog by remember { mutableStateOf(false) }      // reason dialog
    var showActiveConfirm by remember { mutableStateOf(false) }       // confirm going active
    var reasonText by remember { mutableStateOf("") }
    var statusLoading by remember { mutableStateOf(false) }

    // Load current status from Firestore once, then listen for changes
    DisposableEffect(uid) {
        if (uid != null) {
            val reg = FirebaseFirestore.getInstance()
                .collection("users").document(uid)
                .addSnapshotListener { snap, _ ->
                    if (snap != null && snap.exists()) {
                        workStatus      = snap.getString("workStatus") ?: "active"
                        inactiveSinceMs = snap.getLong("statusChangedAtMs") ?: 0L
                    }
                }
            onDispose { reg.remove() }
        } else {
            onDispose {}
        }
    }

    // ── Inactive Reason Dialog ──────────────────────────────────────
    if (showInactiveDialog) {
        val wordCount = reasonText.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }.size
        val canSend   = wordCount >= 1
        AlertDialog(
            onDismissRequest = { /* block dismiss — reason is compulsory */ },
            title = { Text("Why are you going inactive?", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "Please write a reason (min. 1 word). This is required.",
                        fontSize = 13.sp,
                        color = Color(0xFF64748B)
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = reasonText,
                        onValueChange = { reasonText = it },
                        label = { Text("Reason") },
                        placeholder = { Text("e.g. Going for lunch break") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "$wordCount word${if (wordCount == 1) "" else "s"} written",
                        fontSize = 11.sp,
                        color = if (canSend) Color(0xFF16A34A) else Color(0xFF94A3B8)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        statusLoading = true
                        val reason = reasonText.trim()
                        val capturedSinceMs = System.currentTimeMillis()
                        scope.launch {
                            FirestoreSource.updateWorkStatus(
                                status          = "inactive",
                                reason          = reason,
                                name            = displayName,
                                context         = context,
                                inactiveSinceMs = 0L
                            )
                            workStatus      = "inactive"
                            inactiveSinceMs = capturedSinceMs
                            reasonText      = ""
                            statusLoading   = false
                            showInactiveDialog = false
                        }
                    },
                    enabled = canSend && !statusLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    if (statusLoading) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                    else Text("Go Inactive", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showInactiveDialog = false; reasonText = "" }) {
                    Text("Cancel")
                }
            }
        )
    }

    // ── Go Active Confirm Dialog ────────────────────────────────────
    if (showActiveConfirm) {
        AlertDialog(
            onDismissRequest = { showActiveConfirm = false },
            title = { Text("Back to work?", fontWeight = FontWeight.Bold) },
            text  = { Text("Mark yourself as Active?") },
            confirmButton = {
                Button(
                    onClick = {
                        statusLoading = true
                        scope.launch {
                            FirestoreSource.updateWorkStatus(
                                status          = "active",
                                reason          = "",
                                name            = displayName,
                                context         = context,
                                inactiveSinceMs = inactiveSinceMs
                            )
                            workStatus    = "active"
                            statusLoading = false
                            showActiveConfirm = false
                        }
                    },
                    enabled = !statusLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A))
                ) {
                    if (statusLoading) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                    else Text("Go Active", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showActiveConfirm = false }) { Text("Cancel") }
            }
        )
    }

    // Expected Sales & Admin Target (observed from ViewModel)
    val todayDateStr = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date()) }
    val expectedSales by viewModel.expectedSales.observeAsState(0)
    val adminTarget by viewModel.adminTarget.observeAsState("Not Set")

    // Thought of the Day
    var thoughtText by remember { mutableStateOf("Believe you can and you're halfway there.") }
    var thoughtAuthor by remember { mutableStateOf("Theodore Roosevelt") }

    // Fetch data from Firestore/RTDB
    DisposableEffect(uid) {
        if (uid != null) {
            // Firestore Thought of the Day Listener
            val totdListener = FirebaseFirestore.getInstance()
                .collection("settings")
                .document("thoughtOfTheDay")
                .addSnapshotListener { snap, _ ->
                    if (snap != null && snap.exists()) {
                        snap.getString("text")?.let { thoughtText = it }
                        snap.getString("author")?.let { thoughtAuthor = it }
                    }
                }

            onDispose {
                totdListener?.remove()
            }
        } else {
            onDispose {}
        }
    }

    // Scroll state
    val scrollState = rememberScrollState()
    val bgSecondaryColor = Color(0xFFF2F2F7) // matched Flutter's background color exactly

    // ── Inactive elapsed time ticker ─────────────────────────────────
    var inactiveElapsedMins by remember { mutableStateOf(0) }
    LaunchedEffect(workStatus, inactiveSinceMs) {
        while (workStatus == "inactive" && inactiveSinceMs > 0L) {
            inactiveElapsedMins = ((System.currentTimeMillis() - inactiveSinceMs) / 60_000).toInt()
            delay(30_000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgSecondaryColor)
    ) {
        // ── INACTIVE LOCK OVERLAY ─────────────────────────────────────────
        // When employee is inactive, block the entire app with a lock screen.
        // They cannot navigate, call, or use anything until they go Active.
        if (workStatus == "inactive") {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFEF2F2))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { /* consume all touches — block interaction */ },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(32.dp)
                ) {
                    // Lock icon pulsing
                    Text("🔴", fontSize = 56.sp)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "You are Inactive",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFFB91C1C),
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    if (inactiveElapsedMins > 0) {
                        Text(
                            "Inactive for ${inactiveElapsedMins}m",
                            fontSize = 15.sp,
                            color = Color(0xFFDC2626),
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        "App is locked while you are inactive.\nYou cannot make calls or access leads.",
                        fontSize = 14.sp,
                        color = Color(0xFF64748B),
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                    Spacer(Modifier.height(32.dp))
                    Button(
                        onClick = { showActiveConfirm = true },
                        enabled = !statusLoading,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        if (statusLoading) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Text("▶  Go Active Now", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
            return@Box  // Don't render normal dashboard content
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
        ) {

            // ── HERO HEADER ─────────────────────────────────────────
            Card(
                shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp), // matched Flutter's 24.dp
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 24.dp), // matched Flutter padding
                    horizontalAlignment = Alignment.Start
                ) {
                    // Top row: Hamburger + Greeting + Name on left, Bell on right
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(
                            onClick = { (context.findActivity() as? MainActivity)?.openDrawer() },
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .size(40.dp)
                                .background(Color(0xFFF1F5F9), CircleShape)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Menu,
                                contentDescription = "Open Drawer",
                                tint = Color(0xFF475569),
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            // Greeting
                            Text(
                                text = greeting,
                                color = Color(0xFFFF6A00),
                                fontSize = 13.sp,
                                fontFamily = PoppinsFamily,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.2.sp
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            // Name
                            Text(
                                text = "$displayName 👋",
                                color = Color(0xFF0F172A),
                                fontSize = 26.sp,
                                fontFamily = PoppinsFamily,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.5).sp
                            )
                        }

                        // Notification + Profile row
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Bell icon
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFF1F5F9))
                                    .clickable { showAnnouncementsDialog = true },
                                contentAlignment = Alignment.Center
                            ) {
                                androidx.compose.material3.Icon(
                                    imageVector = Icons.Default.Notifications,
                                    contentDescription = "Notifications",
                                    tint = Color(0xFF475569),
                                    modifier = Modifier.size(20.dp)
                                )
                                if (announcementsList.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .align(Alignment.TopEnd)
                                            .offset(x = (-4).dp, y = 4.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFFF6A00))
                                    )
                                }
                            }

                            // Profile icon
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFF1F5F9))
                                    .clickable {
                                        (context.findActivity() as? MainActivity)?.loadFragmentPublic(ProfileFragment(), "Profile")
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                androidx.compose.material3.Icon(
                                    painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_user),
                                    contentDescription = "Profile",
                                    tint = Color(0xFF475569),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // ── Status Toggle Pill ─────────────────────────
                    val isActive = workStatus == "active"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (isActive) Color(0xFFDCFCE7) else Color(0xFFFFE4E6)
                            )
                            .clickable {
                                if (isActive) showInactiveDialog = true
                                else showActiveConfirm = true
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (isActive) Color(0xFF16A34A) else Color(0xFFDC2626))
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (isActive) "Active" else "Inactive",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = if (isActive) Color(0xFF15803D) else Color(0xFFB91C1C),
                                fontFamily = PoppinsFamily
                            )
                        }
                        Text(
                            text = if (isActive) "Tap to go inactive" else "Tap to go active",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8),
                            fontFamily = PoppinsFamily
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // 4 mini stats row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MiniStat(value = totalLeads.toString(), label = "Total", modifier = Modifier.weight(1f))
                        MiniStat(value = totalCalled.toString(), label = "Called", modifier = Modifier.weight(1f))
                        MiniStat(value = busyCount.toString(), label = "Busy", modifier = Modifier.weight(1f))
                        MiniStat(value = salesCount.toString(), label = "Sales", modifier = Modifier.weight(1f))
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            // ── STANDALONE WHITE BANNER ──
            Spacer(modifier = Modifier.height(16.dp)) // matched Flutter height spacer
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(120.dp) // matched Flutter height 120
                    .clip(RoundedCornerShape(20.dp)) // matched Flutter rounded corner 20
                    .background(Color.White)
                    .border(BorderStroke(1.dp, Color(0xFFE2E8F0)), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "INDIA'S LARGEST\nSTUDENT COMMUNITY", // matched Flutter two lines format
                    textAlign = TextAlign.Center,
                    style = androidx.compose.ui.text.TextStyle(
                        color = Color(0xFF0F172A),
                        fontSize = 22.sp, // matched Flutter size 22
                        fontWeight = FontWeight.Black,
                        fontFamily = PoppinsFamily,
                        letterSpacing = 1.2.sp, // matched Flutter letterSpacing 1.2
                        lineHeight = 28.sp
                    )
                )
            }

            // ── TODAY'S TARGETS ──
            Spacer(modifier = Modifier.height(20.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .cleanCardEffect(isClickable = false)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp)
                ) {
                    var showEditExpectedSalesDialog by remember { mutableStateOf(false) }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Expected Sales (Solid White card with soft green tint)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp)) // matched Flutter corner radius 14
                                .background(Color(0xFFECFDF5)) // matched Flutter background green
                                .border(1.dp, Color(0xFFD1FAE5), RoundedCornerShape(14.dp)) // matched Flutter border green
                                .padding(12.dp)
                        ) {
                            Column {
                                Text(
                                    text = "Expected Sales",
                                    color = Color(0xFF047857),
                                    fontSize = 10.sp,
                                    fontFamily = PoppinsFamily,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = expectedSales.toString(),
                                        color = Color(0xFF065F46),
                                        fontSize = 20.sp, // matched Flutter size 20
                                        fontFamily = PoppinsFamily,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFFA7F3D0))
                                            .clickable {
                                                showEditExpectedSalesDialog = true
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Edit,
                                            contentDescription = "Edit",
                                            tint = Color(0xFF065F46),
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Admin Target (Solid White card with soft blue tint)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFEFF6FF)) // matched Flutter background blue
                                .border(1.dp, Color(0xFFDBEAFE), RoundedCornerShape(14.dp)) // matched Flutter border blue
                                .padding(12.dp)
                        ) {
                            Column {
                                Text(
                                    text = "Admin Target",
                                    color = Color(0xFF1D4ED8),
                                    fontSize = 10.sp,
                                    fontFamily = PoppinsFamily,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = adminTarget,
                                    color = Color(0xFF1E40AF),
                                    fontSize = 20.sp, // matched Flutter size 20
                                    fontFamily = PoppinsFamily,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    if (showEditExpectedSalesDialog) {
                        var tempExpectedSales by remember { mutableStateOf(expectedSales.toString()) }
                        AlertDialog(
                            onDismissRequest = { showEditExpectedSalesDialog = false },
                            title = {
                                Text(
                                    text = "Expected Sales",
                                    fontFamily = PoppinsFamily,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF2C3E50)
                                )
                            },
                            text = {
                                OutlinedTextField(
                                    value = tempExpectedSales,
                                    onValueChange = { tempExpectedSales = it },
                                    label = { Text("Enter Expected Sales", fontFamily = PoppinsFamily) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Color(0xFFFF6A00),
                                        focusedLabelColor = Color(0xFFFF6A00),
                                        cursorColor = Color(0xFFFF6A00)
                                    )
                                )
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        val newVal = tempExpectedSales.toIntOrNull() ?: 0
                                        viewModel.updateExpectedSales(newVal)
                                        showEditExpectedSalesDialog = false
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF6A00))
                                ) {
                                    Text("Save", fontFamily = PoppinsFamily, color = Color.White)
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = { showEditExpectedSalesDialog = false }
                                ) {
                                    Text("Cancel", fontFamily = PoppinsFamily, color = Color.Gray)
                                }
                            },
                            containerColor = Color.White,
                            shape = RoundedCornerShape(16.dp)
                        )
                    }
                }
            }

            // ── OVERVIEW SECTION ─────────────────────────────────────
            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFFFF5100)) // matched Flutter vertical orange indicator
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Overview",
                    color = Color(0xFF0F172A),
                    fontSize = 18.sp,
                    fontFamily = PoppinsFamily,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF34C759).copy(alpha = 0.1f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF34C759))
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "LIVE",
                            color = Color(0xFF34C759),
                            fontSize = 10.sp,
                            fontFamily = PoppinsFamily,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                    }
                }
            }

            // ── OVERVIEW CARDS GRID ──────────────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OverviewCard(
                        title = "Total Leads",
                        value = totalLeads,
                        color = Color(0xFFFF5100),
                        iconRes = R.drawable.ic_group,
                        modifier = Modifier.weight(1f),
                        onClick = { onCardClick("Total Leads", "Total Leads") }
                    )
                    OverviewCard(
                        title = "Connected",
                        value = totalConnected,
                        color = Color(0xFF5856D6),
                        iconRes = R.drawable.ic_phone,
                        modifier = Modifier.weight(1f),
                        onClick = { onCardClick("Connected", "Connected") }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OverviewCard(
                        title = "Busy Leads",
                        value = busyCount,
                        color = Color(0xFFFF9500),
                        emoji = "📵",
                        modifier = Modifier.weight(1f),
                        onClick = { onCardClick("Busy", "Busy") }
                    )
                    OverviewCard(
                        title = "Pending Leads",
                        value = totalPending,
                        color = Color(0xFF5856D6),
                        iconRes = R.drawable.ic_clock,
                        modifier = Modifier.weight(1f),
                        onClick = { onCardClick("Pending", "Pending") }
                    )
                }

                // Full Width Sales Done Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(90.dp)
                        .cleanCardEffect(isClickable = true, onClick = { onCardClick("SalesDone", "Sales Done") })
                        .padding(horizontal = 18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFD1FAE5)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "✅", fontSize = 22.sp)
                        }

                        Spacer(modifier = Modifier.width(16.dp))

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "Sales Done",
                                color = Color(0xFF64748B),
                                fontSize = 12.sp,
                                fontFamily = PoppinsFamily,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            AnimatedCounter(
                                targetValue = salesCount,
                                color = Color(0xFF065F46),
                                fontSize = 28.sp
                            )
                        }

                        Text(
                            text = "Leads Converted",
                            color = Color(0xFF047857),
                            fontSize = 12.sp,
                            fontFamily = PoppinsFamily,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // ── THOUGHT OF THE DAY ──────────────────────────────────
            if (thoughtText.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(18.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0xFFFF5100))
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Thought of the Day",
                        color = Color.Black,
                        fontSize = 18.sp,
                        fontFamily = PoppinsFamily,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.3).sp
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 32.dp)
                        .cleanCardEffect(isClickable = false)
                        .border(1.dp, Color(0xFFFF7A00).copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    ) {
                        Text(text = "💡", fontSize = 28.sp)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "\"$thoughtText\"",
                            color = Color.Black,
                            fontSize = 14.sp,
                            fontFamily = PoppinsFamily,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 21.sp
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "— $thoughtAuthor",
                            color = Color(0xFFFF7A00),
                            fontSize = 12.sp,
                            fontFamily = PoppinsFamily,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    if (showAnnouncementsDialog) {
        AlertDialog(
            onDismissRequest = { showAnnouncementsDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("", fontSize = 24.sp)
                    Text(
                        text = "Announcements",
                        fontFamily = PoppinsFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = Color(0xFF111827)
                    )
                }
            },
            text = {
                if (announcementsList.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No announcements published yet.",
                            fontFamily = PoppinsFamily,
                            color = Color(0xFF6B7280),
                            fontSize = 14.sp
                        )
                    }
                } else {
                    val sdf = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp)
                    ) {
                        items(announcementsList) { item ->
                            val text = item["text"] as? String ?: ""
                            val createdAt = item["createdAt"] as? Long ?: 0L
                            val dateStr = if (createdAt > 0L) sdf.format(Date(createdAt)) else ""
                            
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFF9FAFB)),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, Color(0xFFE5E7EB)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp)
                                ) {
                                    Text(
                                        text = text,
                                        fontFamily = PoppinsFamily,
                                        fontSize = 14.sp,
                                        color = Color(0xFF1F2937),
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (dateStr.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = dateStr,
                                            fontFamily = PoppinsFamily,
                                            fontSize = 11.sp,
                                            color = Color(0xFF9CA3AF),
                                            fontWeight = FontWeight.Normal,
                                            modifier = Modifier.align(Alignment.End)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showAnnouncementsDialog = false }
                ) {
                    Text(
                        text = "Close",
                        fontFamily = PoppinsFamily,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF6A00)
                    )
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = Color.White
        )
    }
}

@Composable
fun MiniStat(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF4F2FC))
            .padding(vertical = 12.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = value,
                color = Color(0xFF332D6A),
                fontSize = 22.sp,
                fontFamily = PoppinsFamily,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                color = Color(0xFF6C6C70),
                fontSize = 11.sp,
                fontFamily = PoppinsFamily,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun OverviewCard(
    title: String,
    value: Int,
    color: Color,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    emoji: String? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .cleanCardEffect(isClickable = true, onClick = onClick)
            .height(128.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(color.copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center
            ) {
                if (iconRes != null) {
                    Icon(
                        painter = painterResource(id = iconRes),
                        contentDescription = title,
                        tint = color,
                        modifier = Modifier.size(22.dp)
                    )
                } else if (emoji != null) {
                    Text(text = emoji, fontSize = 22.sp)
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            AnimatedCounter(
                targetValue = value,
                color = Color(0xFF0F172A),
                fontSize = 28.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = title,
                color = Color(0xFF64748B),
                fontSize = 12.sp,
                fontFamily = PoppinsFamily,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.1.sp
            )
        }
    }
}

@Composable
fun AnimatedCounter(
    targetValue: Int,
    color: Color,
    fontSize: androidx.compose.ui.unit.TextUnit
) {
    val animatedValue by animateIntAsState(
        targetValue = targetValue,
        animationSpec = tween(durationMillis = 1200, easing = DecelerateInterpolatorEasing)
    )
    Text(
        text = animatedValue.toString(),
        color = color,
        fontSize = fontSize,
        fontFamily = PoppinsFamily,
        fontWeight = FontWeight.Bold
    )
}

// Hero Image Overlay Mini Stat — frosted glass on dark background
@Composable
fun HeroMiniStat(title: String, value: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.15f))
            .border(1.dp, Color.White.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = value,
                color = Color.White,
                fontSize = 20.sp,
                fontFamily = PoppinsFamily,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = title,
                color = Color.White.copy(alpha = 0.80f),
                fontSize = 10.sp,
                fontFamily = PoppinsFamily,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

// Glassmorphic 3D Card Tactile Translation Click Effect (kept for Hero section)
private fun Modifier.glassy3dCardEffect(
    isClickable: Boolean = true,
    onClick: (() -> Unit)? = null
): Modifier = this.composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed = if (isClickable) interactionSource.collectIsPressedAsState().value else false

    val translationY by animateDpAsState(
        targetValue = if (isPressed) 4.dp else 0.dp,
        animationSpec = tween(100)
    )
    val shadowElevation by animateDpAsState(
        targetValue = if (isPressed) 4.dp else 16.dp,
        animationSpec = tween(100)
    )

    this
        .offset(y = translationY)
        .shadow(
            elevation = shadowElevation,
            shape = RoundedCornerShape(28.dp),
            clip = false
        )
        .background(
            color = Color.White,
            shape = RoundedCornerShape(28.dp)
        )
        .border(
            width = 1.dp,
            color = Color(0xFFF1F5F9),
            shape = RoundedCornerShape(28.dp)
        )
        .then(
            if (isClickable && onClick != null) {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                )
            } else {
                Modifier
            }
        )
}

// iOS-style Clean White Card Effect — solid white background + grey outline border + smooth shadow + scale on press
private fun Modifier.cleanCardEffect(
    isClickable: Boolean = true,
    onClick: (() -> Unit)? = null
): Modifier = this.composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed = if (isClickable) interactionSource.collectIsPressedAsState().value else false
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        )
    )
    val elevation by animateDpAsState(
        targetValue = if (isPressed) 1.dp else 4.dp,
        animationSpec = tween(150)
    )
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .shadow(
            elevation = elevation,
            shape = RoundedCornerShape(20.dp),
            ambientColor = Color.Black.copy(alpha = 0.03f),
            spotColor = Color.Black.copy(alpha = 0.03f)
        )
        .clip(RoundedCornerShape(20.dp))
        .background(Color.White)
        .border(1.dp, Color.Black.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
        .then(
            if (isClickable && onClick != null) {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                )
            } else Modifier
        )
}

// Touch effect helper using Compose states
fun Modifier.shadowWithTouchEffect(): Modifier = this.composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.98f else 1.0f,
        animationSpec = tween(100)
    )
    this
        .scale(scale)
        .shadow(
            elevation = if (isPressed) 1.dp else 4.dp,
            shape = RoundedCornerShape(16.dp),
            clip = false
        )
}

// Decelerate Interpolator easing matching Android system
val DecelerateInterpolatorEasing = Easing { fraction ->
    val t = 1.0f - fraction
    1.0f - t * t
}

// Helper to scale banner back and forth
fun twistTween(duration: Int): TweenSpec<Float> = tween(
    durationMillis = duration,
    easing = FastOutSlowInEasing
)