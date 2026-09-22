package com.adyapan.leaddialer

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationView
import android.widget.Button
import android.widget.TextView
import android.widget.ImageButton
import android.widget.Toast
import android.content.Context
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
class MainActivity : AppCompatActivity(),
    NavigationView.OnNavigationItemSelectedListener {

    private lateinit var drawerLayout        : DrawerLayout
    private lateinit var navView             : NavigationView
    private lateinit var toolbar             : Toolbar
    private lateinit var bottomNav           : BottomNavigationView
    private lateinit var islandNav           : IslandNavBar
    private lateinit var fabGlobalDial       : com.google.android.material.floatingactionbutton.FloatingActionButton
    private var dialGlowAnimator             : android.animation.AnimatorSet? = null

    private lateinit var leadViewModel       : LeadViewModel
    private lateinit var callViewModel       : CallViewModel
    private lateinit var attendanceViewModel : AttendanceViewModel

    private var isPermissionDialogShowing = false
    private var hasPromptedRuntimePermissions = false

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        isPermissionDialogShowing = false
        hasPromptedRuntimePermissions = true
        val phoneStateOk = results[Manifest.permission.READ_PHONE_STATE] ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
        val callLogOk = results[Manifest.permission.READ_CALL_LOG] ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED)
        if (phoneStateOk && callLogOk) {
            CallMonitorService.start(this)
            android.util.Log.d("MainActivity", "CallMonitorService started after permissions granted")
        }
        // Post to message queue to completely unwind stack and prevent StackOverflowError
        window.decorView.post {
            checkPermissionsSequentially()
        }
    }

    /**
     * Sequential Permission Queue System
     * Ensures permission dialogs are shown ONE BY ONE sequentially with zero overlap.
     * Each dialog clearly explains what the permission is for and why it is required.
     */
    private fun checkPermissionsSequentially() {
        if (isPermissionDialogShowing || isFinishing || isDestroyed) return

        // ── STEP 1: Runtime Call & Phone Permissions ──
        val permsNeeded = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permsNeeded += Manifest.permission.POST_NOTIFICATIONS
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            permsNeeded += Manifest.permission.READ_PHONE_STATE
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            permsNeeded += Manifest.permission.READ_CALL_LOG
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permsNeeded += Manifest.permission.RECORD_AUDIO
        }

        if (permsNeeded.isNotEmpty()) {
            if (!hasPromptedRuntimePermissions) {
                isPermissionDialogShowing = true
                val dialog = MaterialAlertDialogBuilder(this)
                    .setTitle("Step 1 of 3: Call & Phone Permissions (Mandatory)")
                    .setMessage(
                        "⚠️ MANDATORY REQUIREMENT FOR ENTERPRISE CRM USAGE:\n\n" +
                        "Adyapan CRM requires access to Call Logs, Phone State, and Audio Recording to perform official call tracking:\n\n" +
                        "1. 📞 Automatic Lead Call Tracking: Automatically detects incoming and outgoing calls made to leads.\n" +
                        "2. ⏱️ Duration & Record Keeping: Measures talk time and automatically updates call stats for company performance reports.\n" +
                        "3. 🎙️ AI Voice Call Summary: Records call audio to generate automated call summaries for your team.\n\n" +
                        "⚠️ IMPLICATIONS OF DENYING: If permissions are not granted, call tracking will not function and your daily work performance will show 0 calls.\n\n" +
                        "Privacy Guarantee: Your data is strictly used for official internal CRM logging and is never shared externally."
                    )
                    .setCancelable(false)
                    .setPositiveButton("Grant Required Permissions") { d, _ ->
                        d.dismiss()
                        requestPermissionLauncher.launch(permsNeeded.toTypedArray())
                    }
                    .create()
                dialog.setOnDismissListener {
                    if (isPermissionDialogShowing) {
                        isPermissionDialogShowing = false
                    }
                }
                dialog.show()
                return
            } else {
                // Permissions were denied in system popup — direct user to App Settings (prevents recursive prompt loop)
                isPermissionDialogShowing = true
                val dialog = MaterialAlertDialogBuilder(this)
                    .setTitle("Permissions Required in App Settings")
                    .setMessage(
                        "⚠️ CALL PERMISSIONS DENIED:\n\n" +
                        "Adyapan CRM requires Call Log & Phone permissions to track calls. Please enable them in App Settings:\n\n" +
                        "1. Tap 'Open Settings' below.\n" +
                        "2. Select 'Permissions'.\n" +
                        "3. Allow Call logs, Phone, and Microphone."
                    )
                    .setCancelable(false)
                    .setPositiveButton("Open Settings") { d, _ ->
                        d.dismiss()
                        isPermissionDialogShowing = false
                        hasPromptedRuntimePermissions = false // Reset so when returning from Settings it re-checks
                        try {
                            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = android.net.Uri.fromParts("package", packageName, null)
                            }
                            startActivity(intent)
                        } catch (_: Exception) {}
                    }
                    .create()
                dialog.setOnDismissListener {
                    if (isPermissionDialogShowing) {
                        isPermissionDialogShowing = false
                    }
                }
                dialog.show()
                return
            }
        } else {
            CallMonitorService.start(this)
        }

        // ── STEP 2: Display Over Other Apps (SYSTEM_ALERT_WINDOW) ──
        if (!android.provider.Settings.canDrawOverlays(this)) {
            isPermissionDialogShowing = true
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle("Step 2 of 3: Display Over Other Apps (Mandatory)")
                .setMessage(
                    "⚠️ MANDATORY REQUIREMENT FOR POST-CALL POPUP:\n\n" +
                    "Adyapan CRM requires 'Display over other apps' permission to present post-call logging windows on your screen:\n\n" +
                    "1. 📱 Post-Call Quick Popup: Automatically displays a pop-up window immediately after every call ends so you can select lead status ('Connected', 'Busy', 'Interested').\n" +
                    "2. ⚡ Speed & Efficiency: Allows updating lead status instantly without needing to manually open the app after each call.\n\n" +
                    "⚠️ IMPLICATIONS OF DENYING: Without this permission, post-call popups cannot appear on your phone, resulting in missing call logs.\n\n" +
                    "Please tap 'Enable in Settings' below and turn ON 'Allow display over other apps' for Adyapan."
                )
                .setCancelable(false)
                .setPositiveButton("Enable in Settings") { d, _ ->
                    d.dismiss()
                    isPermissionDialogShowing = false
                    val intent = Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
                .create()
            dialog.setOnDismissListener {
                if (isPermissionDialogShowing) {
                    isPermissionDialogShowing = false
                }
            }
            dialog.show()
            return
        }

        // ── STEP 3: Allow Background Access (Battery Optimization) ──
        if (AppStartupHelper.shouldShowBatteryGuide(this)) {
            isPermissionDialogShowing = true
            AppStartupHelper.checkAndShowBatteryGuide(this) {
                isPermissionDialogShowing = false
            }
            return
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Disable edge-to-edge
        // This ensures status bar stays clean and content doesn't bleed behind it
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)

        // Force status bar color to match theme background
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = true

        setContentView(R.layout.activity_main)

        // ── Init activity-scoped ViewModels ────────────────────────
        leadViewModel       = ViewModelProvider(this, LeadViewModelFactory(application))[LeadViewModel::class.java]
        callViewModel       = ViewModelProvider(this, CallViewModelFactory(application))[CallViewModel::class.java]
        attendanceViewModel = ViewModelProvider(this, AttendanceViewModelFactory(application))[AttendanceViewModel::class.java]


        // This runs only once per login session — not on every app open.
        val prefs = LoginPage.getEncryptedPrefs(this)
        if (prefs.getBoolean("needs_login_sync", false)) {
            leadViewModel.syncFromFirebaseOnce()
            callViewModel.syncCallRecordsFromFirebase()
            prefs.edit().putBoolean("needs_login_sync", false).apply()
            android.util.Log.d("MainActivity", "Post-login sync triggered")
        }

        // COST FIX: Supabase doc sync — admin only, max once per 6 hours (SharedPrefs throttle)
        // Previously ran for ALL 150 employees on every app open → huge Firestore reads.
        val isAdmin = FirestoreSource.isAdmin
        if (isAdmin) {
            val syncPrefs = getSharedPreferences("cost_prefs", Context.MODE_PRIVATE)
            val lastSyncMs = syncPrefs.getLong("last_supabase_doc_sync_ms", 0L)
            val nowMs = System.currentTimeMillis()
            val sixHoursMs = 6 * 60 * 60 * 1000L
            if (nowMs - lastSyncMs > sixHoursMs) {
                syncPrefs.edit().putLong("last_supabase_doc_sync_ms", nowMs).apply()
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        SupabaseSync.syncSupabaseDocumentsToFirestore(com.google.firebase.firestore.FirebaseFirestore.getInstance())
                    } catch (e: Exception) {
                        android.util.Log.e("MainActivity", "Failed to sync Supabase documents: ${e.message}")
                    }
                }
            }
        }

        // Start sequential permission queue
        checkPermissionsSequentially()




        toolbar      = findViewById(R.id.toolbar)
        drawerLayout = findViewById(R.id.drawerLayout)
        drawerLayout.setStatusBarBackgroundColor(android.graphics.Color.parseColor("#F8F8F5"))
        navView      = findViewById(R.id.navView)
        bottomNav    = findViewById(R.id.bottomNav)
        islandNav    = findViewById(R.id.islandNavBar)
        fabGlobalDial = findViewById(R.id.fabGlobalDial)

        setSupportActionBar(toolbar)

        val toggle = ActionBarDrawerToggle(
            this, drawerLayout, toolbar,
            R.string.navigation_drawer_open,
            R.string.navigation_drawer_close
        )
        drawerLayout.addDrawerListener(toggle)
        toggle.syncState()

        navView.setNavigationItemSelectedListener(this)

        val headerView = navView.getHeaderView(0)
        if (headerView != null) {
            val tvUserName     = headerView.findViewById<TextView>(R.id.tvDrawerUserName)
            val tvUserEmail    = headerView.findViewById<TextView>(R.id.tvDrawerUserEmail)
            val tvAvatarInitial = headerView.findViewById<TextView>(R.id.tvDrawerAvatarInitial)
            val imgAvatarBall  = headerView.findViewById<com.google.android.material.imageview.ShapeableImageView>(R.id.imgDrawerAvatarBall)

            val currentUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
            val name  = currentUser?.displayName?.ifBlank { null }
                ?: LoginPage.getEncryptedPrefs(this).getString("user_name", "Employee") ?: "Employee"
            val email = currentUser?.email?.ifBlank { null } ?: "employee@adyapan.in"

            tvUserName?.text  = name
            tvUserEmail?.text = email

            // Show initial letter avatar (hide cartoon ball)
            val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "E"
            tvAvatarInitial?.text = initial
            tvAvatarInitial?.visibility = android.view.View.VISIBLE
            imgAvatarBall?.visibility   = android.view.View.GONE

            headerView.setOnClickListener {
                drawerLayout.closeDrawer(androidx.core.view.GravityCompat.START)
                loadFragment(ProfileFragment(), "Profile")
            }
        }

        val tvPrivacyPolicy = findViewById<TextView>(R.id.tvDrawerPrivacyPolicy)
        tvPrivacyPolicy?.setOnClickListener {
            try {
                val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://sites.google.com/view/adyapan-crm-policy/home"))
                startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(this, "No browser found to open link", Toast.LENGTH_SHORT).show()
            }
        }


        val btnProfile = findViewById<ImageButton>(R.id.btnProfile)
        btnProfile.setOnClickListener {
            loadFragment(ProfileFragment(), "Profile")
        }

        // ── Notification Bell ────────────────────────────────────────────────
        val btnNotifications = findViewById<ImageButton>(R.id.btnNotifications)
        btnNotifications?.setOnClickListener {
            showNotificationsDialog()
        }

        if (savedInstanceState == null) {
            if (intent?.getBooleanExtra("open_leads", false) == true) {
                loadFragment(LeadsFragment(), "Leads")
                islandNav.setSelectedItemId(R.id.nav_lead)
            } else {
                loadFragment(DashboardFragment(), "Dashboard")
            }
            navView.setCheckedItem(R.id.navDashboard)
            islandNav.setSelectedItemId(R.id.nav_home)
        }

        // Start center button glow animation
        islandNav.post { islandNav.startCenterGlow() }

        // ── Draggable Global Manual Dial FAB ────────────────────────────────
        val dialContainer = findViewById<android.widget.FrameLayout>(R.id.globalDialBtnContainer)
        var dX = 0f
        var dY = 0f
        var isDragging = false

        dialContainer.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    dX = view.x - event.rawX
                    dY = view.y - event.rawY
                    isDragging = false
                    view.animate().scaleX(1.05f).scaleY(1.05f).setDuration(100).start()
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val newX = event.rawX + dX
                    val newY = event.rawY + dY
                    // Only count as dragging if moved significantly
                    if (kotlin.math.abs(view.x - newX) > 10 || kotlin.math.abs(view.y - newY) > 10) {
                        isDragging = true
                    }
                    view.x = newX
                    view.y = newY
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                    if (!isDragging) {
                        // Handle as a click
                        startActivity(
                            Intent(this, DialerActivity::class.java).apply {
                                // SINGLE_TOP: reuse existing Dialer, don't create duplicate on back stack
                                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                        )
                    }
                    true
                }
                else -> false
            }
        }
        
        // Pulsing glow on dial button
        startDialFabGlow()

        // ── Synced Action Bar title, BottomNav and NavDrawer with backstack changes ──
        supportFragmentManager.addOnBackStackChangedListener {
            val currentFragment = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
            android.util.Log.d("MainActivity", "BackStackChanged: currentFragment=$currentFragment")
            val container = findViewById<android.widget.FrameLayout>(R.id.fragmentContainer)
            val params = container.layoutParams as android.widget.RelativeLayout.LayoutParams
            if (currentFragment is DashboardFragment) {
                supportActionBar?.hide()
                toolbar.visibility = android.view.View.GONE
                params.topMargin = 0
            } else {
                supportActionBar?.show()
                toolbar.visibility = android.view.View.VISIBLE
                params.topMargin = toolbar.layoutParams.height
            }
            container.layoutParams = params
            when (currentFragment) {
                is DashboardFragment -> {
                    supportActionBar?.title = "Dashboard"
                    islandNav.setSelectedItemId(R.id.nav_home)
                    navView.setCheckedItem(R.id.navDashboard)
                }
                is LeadsFragment -> {
                    supportActionBar?.title = "Leads"
                    islandNav.setSelectedItemId(R.id.nav_lead)
                    navView.setCheckedItem(R.id.navLeads)
                }
                is CallHistoryFragment -> {
                    supportActionBar?.title = "Call History"
                    islandNav.setSelectedItemId(R.id.nav_center)
                    navView.setCheckedItem(R.id.navCallHistory)
                }
                is ReportsFragment -> {
                    supportActionBar?.title = "Reports"
                    navView.setCheckedItem(R.id.navReports)
                }
                is ProfileFragment -> {
                    supportActionBar?.title = "Profile"
                }
                is EmployeeDocumentsFragment -> {
                    supportActionBar?.title = "Documents"
                    navView.setCheckedItem(R.id.navDocuments)
                }
                is SettingsFragment -> {
                    supportActionBar?.title = "Settings"
                }
                is InboxFragment -> {
                    supportActionBar?.title = "Inbox"
                }
                is CalendarFragment -> {
                    supportActionBar?.title = "Calendar"
                    islandNav.setSelectedItemId(R.id.nav_calendar)
                }
                is FilteredLeadsFragment -> {
                    val filterStatus = currentFragment.arguments?.getString("status") ?: ""
                    val title = when (filterStatus) {
                        "All Called"     -> "All Called Leads"
                        "Wrong Number"   -> "Wrong Number"
                        "Not Connected"  -> "Not Connected"
                        "Busy"           -> "Busy"
                        "Interested"     -> "Interested"
                        "Not Interested" -> "Not Interested"
                        "Pending"        -> "Pending"
                        "HotLead"        -> "Hot Leads"
                        "SalesDone"      -> "Sales Done"
                        "Connected"      -> "Connected"
                        "Total Leads"    -> "Total Leads"
                        else             -> filterStatus
                    }
                    supportActionBar?.title = title
                }
            }
        }

        // ── IslandNavBar listener ────────────────────────────────────────
        islandNav.listener = object : IslandNavBar.OnNavItemSelectedListener {
            override fun onNavItemSelected(itemId: Int) {
                when (itemId) {
                    R.id.nav_home -> {
                        loadFragment(DashboardFragment(), "Dashboard")
                        navView.setCheckedItem(R.id.navDashboard)
                    }
                    R.id.nav_lead -> {
                        loadFragment(LeadsFragment(), "Leads")
                        navView.setCheckedItem(R.id.navLeads)
                    }
                    R.id.nav_center -> {
                        loadFragment(CallHistoryFragment(), "Call History")
                        navView.setCheckedItem(R.id.navCallHistory)
                    }
                    R.id.nav_calendar -> {
                        loadFragment(CalendarFragment(), "Calendar")
                    }
                    R.id.nav_attendance -> {
                        startActivity(Intent(this@MainActivity, AttendanceActivity::class.java))
                    }
                }
            }
        }

        onBackPressedDispatcher.addCallback(this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        drawerLayout.isDrawerOpen(GravityCompat.START) -> {
                            drawerLayout.closeDrawer(GravityCompat.START)
                        }
                        supportFragmentManager.backStackEntryCount > 0 -> {
                            // Reports → FilteredLeads → back = back to Reports
                            supportFragmentManager.popBackStack()
                        }
                        supportFragmentManager
                            .findFragmentById(R.id.fragmentContainer) is DashboardFragment -> {
                            finish()
                        }
                        else -> {
                            loadFragment(DashboardFragment(), "Dashboard")
                            navView.setCheckedItem(R.id.navDashboard)
                            islandNav.setSelectedItemId(R.id.nav_home)
                        }
                    }
                }
            })
    }

    // ── App background mein jaye → Firebase sync ───────────────────────
    // Jab employee app minimize kare ya phone band kare → sab data RTDB mein push
    // Admin ko fresh data milta hai bina real-time Firebase reads ke
    override fun onStop() {
        super.onStop()
        // Cancel glow animation to prevent battery drain in background
        dialGlowAnimator?.cancel()
        val isAdmin = FirestoreSource.isAdmin
        if (!isAdmin) {
            // Sirf employee ke liye sync — admin ka data RTDB se aata hai directly
            Log.d("MainActivity", "onStop: triggering background sync to Firebase")
            callViewModel.forceSyncNow()
        }
    }

    // ── Global call-popup handler ─────────────────────────────────────────────────
    // Session flag — prevents showing the pending popup more than once per session.
    // Resets to false every time MainActivity is created (new session).
    private var pendingPopupShownThisSession = false

    override fun onResume() {
        super.onResume()
        // Force white status bar every time MainActivity comes to foreground
        // (prevents orange bleeding from DrawerLayout colorPrimary or other activities)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = true
        checkAndShowCallPopup()
        checkPermissionsSequentially()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Restore white status bar whenever window regains focus
        // (BottomSheetDialog / other dialogs can leave orange scrim on status bar)
        if (hasFocus) {
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
                .isAppearanceLightStatusBars = true
        }
    }

    override fun onStart() {
        super.onStart()
        checkAndShowCallPopup()
        syncBottomNavSelection()

        // ── Sequential Permission Queue (Runtime, Overlay, Battery) ──
        checkPermissionsSequentially()

        // ── Startup Healer — fix any duration=0 call records from last 48h ──
        AppStartupHelper.healZeroDurationRecords(this)

        // ── Old Leads Cleanup — delete called leads >7 days from phone storage ──
        AppStartupHelper.cleanOldLeadsFromRoom(this)
        AppStartupHelper.cleanOldCallRecordsFromRtdb(this)
        AppStartupHelper.cleanOldAttendanceSelfies(this)

        // ── Offline Call Records Sync — Push any unsynced today calls to Firebase ──
        AppStartupHelper.syncPendingCallsToFirebase(this)

        // ── Re-show popup if employee hasn't responded to a previous call ────
        if (!pendingPopupShownThisSession && CallPopupNotifier.hasPending(this)) {
            pendingPopupShownThisSession = true
            CallPopupNotifier.reshowIfPending(this)
        }
    }


    private fun syncBottomNavSelection() {
        val currentFragment = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
        when (currentFragment) {
            is DashboardFragment -> {
                islandNav.setSelectedItemId(R.id.nav_home)
                navView.setCheckedItem(R.id.navDashboard)
            }
            is LeadsFragment -> {
                islandNav.setSelectedItemId(R.id.nav_lead)
                navView.setCheckedItem(R.id.navLeads)
            }
            is CallHistoryFragment -> {
                islandNav.setSelectedItemId(R.id.nav_center)
                navView.setCheckedItem(R.id.navCallHistory)
            }
            is CalendarFragment -> {
                islandNav.setSelectedItemId(R.id.nav_calendar)
            }
        }
    }

    private fun checkAndShowCallPopup() {
        val prefs     = getSharedPreferences(CallManager.PREF_NAME, Context.MODE_PRIVATE)
        val isPending = prefs.getBoolean(CallManager.KEY_PENDING, false)

        // ── FIX: callActive resets to false when app is KILLED then reopened ──
        if (!CallManager.callActive && !isPending) return

        lifecycleScope.launch(Dispatchers.IO) {
            val record = CallManager.checkOnResume(this@MainActivity)
            Log.d("MainActivity", "checkCallPopup (fallback): record=$record | callActive=${CallManager.callActive} | isPending=$isPending")

            if (record != null) {
                CallManager.callActive = false
                val calledAtStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(record.calledAt))
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        showCallStatusDialog(record, calledAtStr)
                        CalledNumbersCache.clear(this@MainActivity)
                    }
                }
            } else {
                // ── Catch-all duration fix ───────────────────────────────────────
                if (isPending) {
                    fixPreliminaryRecordDurationFromCallLog(prefs)
                }
            }
        }
    }

    /** Scan CallLog for any call matching our pending number and update duration=0 records. */
    private fun fixPreliminaryRecordDurationFromCallLog(prefs: android.content.SharedPreferences) {
        val savedPhone = prefs.getString("call_phone", "") ?: ""
        val startTime  = prefs.getLong("call_start_time", 0L)
        if (savedPhone.isBlank() || startTime == 0L) return

        val cleanSavedPhone = savedPhone.filter { it.isDigit() }.takeLast(10)

        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val cursor = contentResolver.query(
                    android.provider.CallLog.Calls.CONTENT_URI,
                    arrayOf(
                        android.provider.CallLog.Calls.NUMBER,
                        android.provider.CallLog.Calls.DATE,
                        android.provider.CallLog.Calls.DURATION
                    ),
                    "${android.provider.CallLog.Calls.DATE} > ?",
                    arrayOf((startTime - 30_000L).toString()),
                    "${android.provider.CallLog.Calls.DATE} DESC LIMIT 10"
                )
                cursor?.use {
                    while (it.moveToNext()) {
                        val numIdx = it.getColumnIndex(android.provider.CallLog.Calls.NUMBER)
                        val durIdx = it.getColumnIndex(android.provider.CallLog.Calls.DURATION)
                        if (numIdx < 0 || durIdx < 0) continue
                        val logNum  = (it.getString(numIdx) ?: "").filter { c -> c.isDigit() }.takeLast(10)
                        val dur     = it.getLong(durIdx)
                        if (logNum != cleanSavedPhone || dur <= 0L) continue

                        // Found matching call with real duration — update Room DB
                        val dao = AppDatabase.getInstance(applicationContext).callRecordDao()
                        dao.updateDurationAndStatus(cleanSavedPhone, startTime, dur, "Dialed")
                        Log.d("MainActivity", "Catch-all fix: updated duration=${dur}s for $savedPhone")

                        // Also push to RTDB
                        try {
                            FirestoreSource.saveCallRecord(
                                CallRecord(phone = savedPhone, name = prefs.getString("call_name","") ?: "",
                                    duration = dur, calledAt = startTime, status = "Dialed")
                            )
                        } catch (_: Exception) {}

                        // Clear pending so it doesn't re-trigger
                        prefs.edit().putBoolean(CallManager.KEY_PENDING, false).apply()
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e("MainActivity", "fixPreliminaryRecordDuration error: ${e.message}")
            }
        }
    }

    private fun showCallStatusDialog(record: CallRecord, calledAtStr: String) {
        val dialog = BottomSheetDialog(this)
        val view   = layoutInflater.inflate(R.layout.bottom_sheet_call_status, null)
        dialog.setContentView(view)

        view.findViewById<TextView>(R.id.tvTitle).text   = "Call Summary"
        view.findViewById<TextView>(R.id.tvDetails).text =
            "${record.name} • ${CallManager.formatDuration(record.duration)}"
        view.findViewById<TextView>(R.id.tvCallTime).text = "Called at: $calledAtStr"

        val lead = CallManager.currentLead

        fun saveStatus(selected: String) {
            if (lead != null) {
                if (lead.id != 0) leadViewModel.updateStatus(lead, selected)
                else leadViewModel.insert(lead.copy(status = selected, calledAt = System.currentTimeMillis()))
            }
            callViewModel.saveRecord(record.copy(status = selected))

            val appCtx = applicationContext
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val allLeads = withContext(Dispatchers.Main) { leadViewModel.allLeads.value ?: emptyList() }
                    SheetsSync.syncAllLeads(appCtx, allLeads)
                    val allRecords = AppDatabase.getInstance(appCtx).callRecordDao().getAllOnce()
                    SheetsSync.syncCallRecords(appCtx, allRecords)
                } catch (e: Exception) {
                    Log.e("MainActivity", "Sync error: ${e.message}")
                }
            }

            dialog.dismiss()
            Toast.makeText(this, "$selected", Toast.LENGTH_SHORT).show()

            // WhatsApp follow-up for Interested, Busy, Not Connected
            if (selected == "Interested" || selected == "Busy" || selected == "Not Connected") {
                val frag = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
                if (frag is LeadsFragment) {
                    frag.showWhatsAppDialog(record, selected)
                } else {
                    // Use commitAllowingStateLoss to prevent IllegalStateException
                    // when Activity state is already saved (e.g., app briefly backgrounded)
                    supportFragmentManager
                        .beginTransaction()
                        .replace(R.id.fragmentContainer, LeadsFragment())
                        .commitAllowingStateLoss()
                    val newFrag = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
                    if (newFrag is LeadsFragment) {
                        newFrag.showWhatsAppDialog(record, selected)
                    }
                }
            }
        }

        view.findViewById<Button>(R.id.btnConnected).setOnClickListener     { saveStatus("Wrong Number")  }
        view.findViewById<Button>(R.id.btnNotConnected).setOnClickListener  { saveStatus("Not Connected")  }
        view.findViewById<Button>(R.id.btnBusy).setOnClickListener          { saveStatus("Busy")           }
        view.findViewById<Button>(R.id.btnInterested).setOnClickListener    { saveStatus("Interested")     }
        view.findViewById<Button>(R.id.btnNotInterested).setOnClickListener { saveStatus("Not Interested") }
        view.findViewById<Button>(R.id.btnSkip).setOnClickListener          { dialog.dismiss()             }

        dialog.show()
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        // Close drawer first → then load fragment for smooth animation
        drawerLayout.closeDrawer(GravityCompat.START)

        drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerClosed(drawerView: android.view.View) {
                drawerLayout.removeDrawerListener(this)
                when (item.itemId) {
                    R.id.navDashboard -> {
                        loadFragment(DashboardFragment(), "Dashboard")
                        islandNav.setSelectedItemId(R.id.nav_home)
                    }
                    R.id.navLeads -> {
                        loadFragment(LeadsFragment(), "Leads")
                        islandNav.setSelectedItemId(R.id.nav_lead)
                    }
                    R.id.navCallHistory -> {
                        loadFragment(CallHistoryFragment(), "Call History")
                        islandNav.setSelectedItemId(R.id.nav_center)
                    }
                    R.id.navReports -> {
                        supportFragmentManager.popBackStack(null,
                            androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
                        loadFragment(ReportsFragment(), "Reports")
                    }
                    R.id.navInbox -> {
                        loadFragment(InboxFragment(), "Inbox")
                        // Inbox has no IslandNav equivalent — deselect all
                        islandNav.setSelectedItemId(-1)
                    }
                    R.id.navDocuments -> {
                        loadFragment(EmployeeDocumentsFragment(), "Documents")
                        islandNav.setSelectedItemId(-1)
                    }
                    R.id.navSettings -> {
                        loadFragment(SettingsFragment(), "Settings")
                        islandNav.setSelectedItemId(-1)
                    }
                    R.id.navLogout -> {
                        MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle("Logout")
                            .setMessage("Are you sure you want to logout?")
                            .setPositiveButton("Logout") { _, _ ->
                                val progressDialog = MaterialAlertDialogBuilder(this@MainActivity)
                                    .setTitle("Syncing Data")
                                    .setMessage("Uploading pending call records to cloud before logout...")
                                    .setCancelable(false)
                                    .create()
                                progressDialog.show()
                                LoginPage.logout(this@MainActivity) {
                                    progressDialog.dismiss()
                                    val intent = Intent(this@MainActivity, LoginPage::class.java)
                                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                    startActivity(intent)
                                    finish()
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
        })
        return true
    }

    fun openDrawer() {
        drawerLayout.openDrawer(GravityCompat.START)
    }

    // ── Notification Dialog (Compose) ────────────────────────────────────────
    private fun showNotificationsDialog() = showNotificationsDialogPublic()

    fun showNotificationsDialogPublic() {
        val dialog = BottomSheetDialog(this)

        // Disable edge-to-edge so Material3 BottomSheetDialog doesn't
        // make status bar transparent (which bleeds the orange scrim through)
        dialog.window?.apply {
            @Suppress("DEPRECATION")
            statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
            androidx.core.view.WindowInsetsControllerCompat(this, decorView)
                .isAppearanceLightStatusBars = true
        }

        // Restore activity status bar to white after dialog closes
        dialog.setOnDismissListener {
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.parseColor("#F8F8F5")
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView)
                .isAppearanceLightStatusBars = true
        }

        val cv = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                MaterialTheme {
                    NotificationsContent(onDismiss = { dialog.dismiss() })
                }
            }
        }
        dialog.setContentView(cv)
        dialog.show()
    }
    internal fun loadFragment(fragment: Fragment, title: String) {
        val container = findViewById<android.widget.FrameLayout>(R.id.fragmentContainer)
        val params = container.layoutParams as android.widget.RelativeLayout.LayoutParams
        if (fragment is DashboardFragment) {
            supportActionBar?.hide()
            toolbar.visibility = android.view.View.GONE
            params.topMargin = 0
        } else {
            supportActionBar?.show()
            toolbar.visibility = android.view.View.VISIBLE
            params.topMargin = toolbar.layoutParams.height
        }
        container.layoutParams = params
        supportActionBar?.title = title
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
    }

    /** Load fragment and add to backstack (use for drill-down navigation like Reports → FilteredLeads) */
    internal fun loadFragmentWithBack(fragment: Fragment, title: String) {
        val container = findViewById<android.widget.FrameLayout>(R.id.fragmentContainer)
        val params = container.layoutParams as android.widget.RelativeLayout.LayoutParams
        if (fragment is DashboardFragment) {
            supportActionBar?.hide()
            toolbar.visibility = android.view.View.GONE
            params.topMargin = 0
        } else {
            supportActionBar?.show()
            toolbar.visibility = android.view.View.VISIBLE
            params.topMargin = toolbar.layoutParams.height
        }
        container.layoutParams = params
        supportActionBar?.title = title
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .addToBackStack(null)
            .commit()
    }

    fun loadFragmentPublic(fragment: Fragment, title: String) = loadFragment(fragment, title)

    fun navigateTo(navItemId: Int) {
        islandNav.setSelectedItemId(navItemId)
    }

    private fun startDialFabGlow() {
        val glowView = findViewById<android.view.View>(R.id.dialBtnGlow) ?: return

        val scaleX = android.animation.ObjectAnimator.ofFloat(glowView, "scaleX", 1f, 1.5f, 1f)
        val scaleY = android.animation.ObjectAnimator.ofFloat(glowView, "scaleY", 1f, 1.5f, 1f)
        val alpha  = android.animation.ObjectAnimator.ofFloat(glowView, "alpha", 0.5f, 0f, 0.5f)

        scaleX.duration = 1800
        scaleY.duration = 1800
        alpha.duration  = 1800

        scaleX.repeatCount = android.animation.ValueAnimator.INFINITE
        scaleY.repeatCount = android.animation.ValueAnimator.INFINITE
        alpha.repeatCount  = android.animation.ValueAnimator.INFINITE

        val set = android.animation.AnimatorSet()
        set.playTogether(scaleX, scaleY, alpha)
        set.start()
        dialGlowAnimator = set
    }

    private fun showDirectSaleDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_direct_sale, null)
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setView(view)
            .setCancelable(true)
            .create()

        val etName = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.etCustomerName)
        val etPhone = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.etCustomerPhone)
        val btnSubmit = view.findViewById<android.widget.Button>(R.id.btnSubmitDirectSale)
        val btnCancel = view.findViewById<android.widget.Button>(R.id.btnCancelDirectSale)

        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        btnSubmit.setOnClickListener {
            val name = etName.text?.toString()?.trim() ?: ""
            val phone = etPhone.text?.toString()?.trim() ?: ""

            if (name.isEmpty()) {
                android.widget.Toast.makeText(this, "Please enter customer name", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (phone.length < 10) {
                android.widget.Toast.makeText(this, "Please enter a valid 10-digit phone number", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // Disable submit to prevent double-click
            btnSubmit.isEnabled = false
            btnSubmit.text = "Submitting..."

            lifecycleScope.launch {
                val success = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        val saved = FirestoreSource.saveDirectSale(name, phone)
                        if (saved) {
                            val appCtx = applicationContext
                            val calledAtMs = System.currentTimeMillis()
                            
                            val callRecord = CallRecord(
                                id = 0,
                                name = name,
                                phone = phone,
                                status = "Interested",
                                duration = 0L,
                                calledAt = calledAtMs,
                                note = "Direct Sale (No call via app)"
                            )
                            
                            val lead = Lead(
                                id = 0,
                                name = name,
                                phone = phone,
                                status = "Interested",
                                notes = "Direct Sale (No call via app)",
                                calledAt = calledAtMs,
                                duration = 0,
                                firestoreId = "${com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid}_${phone.filter { it.isDigit() }}",
                                collegeName = "",
                                collegeCity = "",
                                isHotLead = false,
                                calledBy = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: "",
                                salesDone = true
                            )

                            // Write call record row to Google Sheets
                            SheetsSync.syncCallRecords(appCtx, listOf(callRecord))
                            // Mark this row as SALES DONE ( Yes) via syncAllLeads
                            SheetsSync.syncAllLeads(appCtx, listOf(lead))
                        }
                        saved
                    } catch (e: java.lang.Exception) {
                        android.util.Log.e("MainActivity", "Direct sale sync error: ${e.message}")
                        false
                    }
                }

                if (success) {
                    android.widget.Toast.makeText(this@MainActivity, "Direct sale logged successfully!", android.widget.Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } else {
                    android.widget.Toast.makeText(this@MainActivity, "Failed to save sale. Please try again.", android.widget.Toast.LENGTH_SHORT).show()
                    btnSubmit.isEnabled = true
                    btnSubmit.text = "Submit Direct Sale"
                }
            }
        }

        dialog.show()
    }
}