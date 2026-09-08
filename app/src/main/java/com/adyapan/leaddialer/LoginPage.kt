package com.adyapan.leaddialer

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Patterns
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.lifecycleScope
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

class LoginPage : AppCompatActivity() {

    private val auth = FirebaseAuth.getInstance()
    private lateinit var prefs: SharedPreferences

    companion object {
        const val PREF_NAME = "adyapan_prefs"
        const val KEY_IS_LOGGED_IN = "is_logged_in"
        const val KEY_EMAIL = "saved_email"
        const val KEY_EMPLOYEE_NAME = "employee_name"

        fun getEncryptedPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            return try {
                EncryptedSharedPreferences.create(
                    context,
                    PREF_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (e: Exception) {
                android.util.Log.w("LoginPage", "EncryptedSharedPrefs corrupted — resetting (${e.message})")
                try {
                    val prefsFile = File(context.filesDir.parent, "shared_prefs/$PREF_NAME.xml")
                    if (prefsFile.exists()) prefsFile.delete()
                } catch (ignored: Exception) { }

                EncryptedSharedPreferences.create(
                    context,
                    PREF_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            }
        }

        fun logout(context: Context, onSyncDone: (() -> Unit)? = null) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                try {
                    val db = AppDatabase.getInstance(context)
                    val pendingLeads = db.leadDao().getAllOnce()
                    val pendingCalls = db.callRecordDao().getAllOnce()

                    if (pendingLeads.isNotEmpty()) {
                        FirestoreSource.saveLeadsBatch(pendingLeads)
                    }
                    if (pendingCalls.isNotEmpty()) {
                        FirestoreSource.saveCallRecordsBatch(pendingCalls)
                    }

                    if (pendingLeads.isNotEmpty()) {
                        try {
                            SheetsSync.syncAllLeads(context, pendingLeads)
                        } catch (e: Exception) { }
                    }

                    db.leadDao().deleteAll()
                    db.callRecordDao().deleteAll()
                } catch (e: Exception) { }

                withContext(Dispatchers.Main) {
                    FirebaseAuth.getInstance().signOut()
                    FirestoreSource.clearAdminStatus()
                    CalledNumbersCache.clear(context)
                    getEncryptedPrefs(context)
                        .edit()
                        .putBoolean(KEY_IS_LOGGED_IN, false)
                        .putBoolean("needs_login_sync", true)
                        .remove(KEY_EMAIL)
                        .remove(KEY_EMPLOYEE_NAME)
                        .apply()

                    onSyncDone?.invoke()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getEncryptedPrefs(this)

        // Auto login check
        if (auth.currentUser != null && prefs.getBoolean(KEY_IS_LOGGED_IN, false)) {
            lifecycleScope.launch {
                routeByAdminStatus()
            }
            return
        }

        setContent {
            com.adyapan.leaddialer.ui.theme.LeadDialerTheme {
                LoginScreenContent()
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun LoginScreenContent() {
        var email by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var isPasswordVisible by remember { mutableStateOf(false) }
        var isLoggingIn by remember { mutableStateOf(false) }
        var showForgotDialog by remember { mutableStateOf(false) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFF2F2F7)) // iOS bgSecondary
        ) {
            // Background orange radial blob top-left
            Box(
                modifier = Modifier
                    .size(260.dp)
                    .offset(x = (-60).dp, y = (-80).dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFFFF7A00).copy(alpha = 0.25f), Color.Transparent)
                        )
                    )
            )

            // Background pink radial blob bottom-right
            Box(
                modifier = Modifier
                    .size(220.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 40.dp, y = 60.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFFFF2D55).copy(alpha = 0.2f), Color.Transparent)
                        )
                    )
            )

            // Main UI Column
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.Start
            ) {
                Spacer(modifier = Modifier.height(28.dp))

                // Brand Logo Box
                Image(
                    painter = painterResource(id = R.drawable.adyapan1),
                    contentDescription = "Logo",
                    modifier = Modifier
                        .size(95.dp)
                        .align(Alignment.CenterHorizontally),
                    contentScale = ContentScale.Fit
                )

                Spacer(modifier = Modifier.height(28.dp))

                Text(
                    text = "Welcome Back 👋",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1C1C1E)
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "Let's close more deals today!",
                    fontSize = 14.sp,
                    color = Color(0xFF6C6C70)
                )

                Spacer(modifier = Modifier.height(36.dp))

                // Email Input
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    placeholder = { Text("Email address", color = Color(0xFFAEAEB2)) },
                    leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, tint = Color(0xFFAEAEB2)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFFFF7A00),
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color(0xFFE5E5EA),
                        unfocusedContainerColor = Color(0xFFE5E5EA),
                        cursorColor = Color(0xFFFF7A00)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Password Input
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = { Text("Password", color = Color(0xFFAEAEB2)) },
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = Color(0xFFAEAEB2)) },
                    trailingIcon = {
                        IconButton(onClick = { isPasswordVisible = !isPasswordVisible }) {
                            Icon(
                                imageVector = if (isPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = null,
                                tint = Color(0xFFAEAEB2)
                            )
                        }
                    },
                    visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFFFF7A00),
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color(0xFFE5E5EA),
                        unfocusedContainerColor = Color(0xFFE5E5EA),
                        cursorColor = Color(0xFFFF7A00)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Forgot Password Button
                Text(
                    text = "Forgot Password?",
                    color = Color(0xFFFF7A00),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.End)
                        .clickable { showForgotDialog = true }
                        .padding(8.dp)
                )

                Spacer(modifier = Modifier.height(28.dp))

                // Sign In Button (Gradient style matching Flutter)
                Button(
                    onClick = {
                        if (email.isBlank()) {
                            Toast.makeText(this@LoginPage, "Email required", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        if (!Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) {
                            Toast.makeText(this@LoginPage, "Invalid email", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        if (password.isBlank()) {
                            Toast.makeText(this@LoginPage, "Password required", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        if (password.length < 6) {
                            Toast.makeText(this@LoginPage, "Minimum 6 characters", Toast.LENGTH_SHORT).show()
                            return@Button
                        }

                        isLoggingIn = true
                        executeLogin(email.trim(), password.trim()) { success ->
                            isLoggingIn = success
                        }
                    },
                    enabled = !isLoggingIn,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                    contentPadding = PaddingValues(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(Color(0xFFFF7A00), Color(0xFF8B5CF6))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isLoggingIn) {
                            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Text("🔥  Login", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(32.dp))

                // Footer matching Flutter
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Powered by SR'S ADYAPAN PRIVATE LIMITED",
                        color = Color(0xFFAEAEB2),
                        fontSize = 11.sp
                    )
                }

                Spacer(modifier = Modifier.height(40.dp))
            }
        }

        if (showForgotDialog) {
            ForgotPasswordComposeDialog(
                initialEmail = email,
                onDismiss = { showForgotDialog = false }
            )
        }
    }

    @Composable
    fun ForgotPasswordComposeDialog(initialEmail: String, onDismiss: () -> Unit) {
        var resetEmail by remember { mutableStateOf(initialEmail) }
        var isSending by remember { mutableStateOf(false) }

        Dialog(onDismissRequest = onDismiss) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "Forgot Password",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = Color(0xFF1C1C1E)
                    )
                    Text(
                        text = "Enter your email to receive a reset link.",
                        fontSize = 13.sp,
                        color = Color(0xFF6C6C70)
                    )
                    OutlinedTextField(
                        value = resetEmail,
                        onValueChange = { resetEmail = it },
                        placeholder = { Text("Email address") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFFFF7A00),
                            unfocusedBorderColor = Color(0xFFE5E5EA)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (resetEmail.isBlank() || !Patterns.EMAIL_ADDRESS.matcher(resetEmail.trim()).matches()) {
                                Toast.makeText(this@LoginPage, "Enter a valid email", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            isSending = true
                            auth.sendPasswordResetEmail(resetEmail.trim())
                                .addOnSuccessListener {
                                    Toast.makeText(this@LoginPage, "Reset link sent! Check your email.", Toast.LENGTH_LONG).show()
                                    onDismiss()
                                }
                                .addOnFailureListener {
                                    isSending = false
                                    Toast.makeText(this@LoginPage, "Failed: ${it.message}", Toast.LENGTH_LONG).show()
                                }
                        },
                        enabled = !isSending,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF7A00)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Send Reset Link", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    private fun executeLogin(email: String, password: String, onDone: (Boolean) -> Unit) {
        // Clear auth cache SharedPreferences first
        try {
            val firebaseAuthPrefs = getSharedPreferences(
                "com.google.firebase.auth.api.Store",
                Context.MODE_PRIVATE
            )
            firebaseAuthPrefs.edit().clear().apply()
        } catch (e: Exception) { }
        auth.signOut()

        auth.signInWithEmailAndPassword(email, password)
            .addOnSuccessListener {
                val employeeName = auth.currentUser?.displayName
                    ?.takeIf { name -> name.isNotBlank() }
                    ?: email.substringBefore("@")

                prefs.edit()
                    .putBoolean(KEY_IS_LOGGED_IN, true)
                    .putString(KEY_EMAIL, email)
                    .putString(KEY_EMPLOYEE_NAME, employeeName)
                    .apply()

                FirebaseMessaging.getInstance().token
                    .addOnSuccessListener { token ->
                        val uid = auth.currentUser?.uid ?: return@addOnSuccessListener
                        FirebaseFirestore.getInstance()
                            .collection("admins")
                            .document(uid)
                            .get()
                            .addOnSuccessListener { adminDoc ->
                                if (adminDoc.exists()) {
                                    saveUserRole(uid, employeeName, email, token, "admin")
                                } else {
                                    FirebaseFirestore.getInstance()
                                        .collection("hrs")
                                        .document(uid)
                                        .get()
                                        .addOnSuccessListener { hrDoc ->
                                            val role = if (hrDoc.exists()) "hr" else "employee"
                                            saveUserRole(uid, employeeName, email, token, role)
                                        }
                                        .addOnFailureListener {
                                            saveUserRole(uid, employeeName, email, token, "employee")
                                        }
                                }
                            }
                            .addOnFailureListener {
                                saveUserRole(uid, employeeName, email, token, "employee")
                            }
                    }

                Toast.makeText(this, "Let's Close More Deals Today", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    routeByAdminStatus()
                }
            }
            .addOnFailureListener { exception ->
                val isPinError = exception.message?.contains("Pin verification failed", ignoreCase = true) == true
                        || exception.message?.contains("internal error", ignoreCase = true) == true

                if (isPinError) {
                    try {
                        val firebaseAuthPrefs = getSharedPreferences(
                            "com.google.firebase.auth.api.Store",
                            Context.MODE_PRIVATE
                        )
                        firebaseAuthPrefs.edit().clear().apply()
                    } catch (e: Exception) { }
                    auth.signOut()

                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        auth.signInWithEmailAndPassword(email, password)
                            .addOnSuccessListener {
                                Toast.makeText(this, "Let's Close More Deals Today", Toast.LENGTH_SHORT).show()
                                lifecycleScope.launch { routeByAdminStatus() }
                            }
                            .addOnFailureListener { retryEx ->
                                onDone(false)
                                val retryMsg = when {
                                    retryEx is FirebaseAuthInvalidUserException -> "Account not found. Check email"
                                    retryEx is FirebaseAuthInvalidCredentialsException -> "Wrong password"
                                    retryEx.message?.contains("network", ignoreCase = true) == true -> "Network error. Check internet"
                                    else -> "Retry error: ${retryEx.message}"
                                }
                                Toast.makeText(this, retryMsg, Toast.LENGTH_LONG).show()
                            }
                    }, 300)
                } else {
                    onDone(false)
                    val errorMsg = when (exception) {
                        is FirebaseAuthInvalidUserException -> "User not found"
                        is FirebaseAuthInvalidCredentialsException -> "Wrong password"
                        else -> "Login failed: ${exception.message}"
                    }
                    Toast.makeText(this, errorMsg, Toast.LENGTH_SHORT).show()
                }
            }
    }

    private suspend fun routeByAdminStatus() {
        val uid = auth.currentUser?.uid
        if (uid == null) {
            goToMain()
            return
        }

        val firestore = FirebaseFirestore.getInstance()

        val isAdmin = try {
            withContext(Dispatchers.IO) {
                val adminDoc = firestore.collection("admins").document(uid).get().await()
                if (adminDoc.exists()) {
                    true
                } else {
                    val userDoc = firestore.collection("users").document(uid).get().await()
                    val role = userDoc?.getString("role")?.lowercase() ?: ""
                    val isAdm = role == "admin"
                    if (isAdm) {
                        // Ensure admins/{uid} document exists for future fast lookups
                        firestore.collection("admins").document(uid)
                            .set(mapOf("email" to (auth.currentUser?.email ?: ""), "createdAt" to System.currentTimeMillis()), SetOptions.merge())
                    }
                    isAdm
                }
            }
        } catch (e: Exception) {
            false
        }

        FirestoreSource.setAdminStatus(isAdmin)

        // Subscribe this device to FCM topic so Cloud Function can send
        // announcements in one shot without looping through user tokens.
        FirebaseMessaging.getInstance().subscribeToTopic("all_employees")

        if (isAdmin) {
            startActivity(Intent(this, AdminPanelActivity::class.java))
            finish()
        } else {
            val isHR = try {
                withContext(Dispatchers.IO) {
                    val hrDoc = firestore.collection("hrs").document(uid).get().await()
                    if (hrDoc.exists()) {
                        true
                    } else {
                        val userDoc = firestore.collection("users").document(uid).get().await()
                        val role = userDoc?.getString("role")?.lowercase() ?: ""
                        val desig = userDoc?.getString("designation")?.lowercase() ?: ""
                        role == "hr" || desig.contains("hr")
                    }
                }
            } catch (e: Exception) {
                false
            }

            FirestoreSource.setHRStatus(isHR, this)

            if (isHR) {
                startActivity(Intent(this, HRPanelActivity::class.java))
            } else {
                Toast.makeText(this, "Logged in as Employee (UID: $uid)", Toast.LENGTH_LONG).show()
                goToMain()
            }
            finish()
        }
    }

    private fun goToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun saveUserRole(uid: String, fallbackName: String, email: String, token: String, role: String) {
        val userDocRef = FirebaseFirestore.getInstance().collection("users").document(uid)
        userDocRef.get().addOnSuccessListener { doc ->
            val existingName = doc.getString("name")?.takeIf { it.isNotBlank() }
                ?: doc.getString("displayName")?.takeIf { it.isNotBlank() }
                ?: auth.currentUser?.displayName?.takeIf { it.isNotBlank() }
                ?: fallbackName.replaceFirstChar { it.uppercase() }

            if (auth.currentUser?.displayName != existingName) {
                try {
                    val profileUpdates = com.google.firebase.auth.UserProfileChangeRequest.Builder()
                        .setDisplayName(existingName)
                        .build()
                    auth.currentUser?.updateProfile(profileUpdates)
                } catch (_: Exception) { }
            }

            prefs.edit().putString(KEY_EMPLOYEE_NAME, existingName).apply()

            FirebaseInstallations.getInstance().id
                .addOnSuccessListener { fid ->
                    userDocRef.set(
                        mapOf(
                            "name" to existingName,
                            "displayName" to existingName,
                            "email" to email,
                            "fcmToken" to token,
                            "role" to role,
                            "activeDeviceId" to fid
                        ),
                        SetOptions.merge()
                    )
                }
                .addOnFailureListener {
                    userDocRef.set(
                        mapOf(
                            "name" to existingName,
                            "displayName" to existingName,
                            "email" to email,
                            "fcmToken" to token,
                            "role" to role
                        ),
                        SetOptions.merge()
                    )
                }
        }.addOnFailureListener {
            val resolved = fallbackName.replaceFirstChar { it.uppercase() }
            FirebaseInstallations.getInstance().id
                .addOnSuccessListener { fid ->
                    userDocRef.set(
                        mapOf(
                            "name" to resolved,
                            "displayName" to resolved,
                            "email" to email,
                            "fcmToken" to token,
                            "role" to role,
                            "activeDeviceId" to fid
                        ),
                        SetOptions.merge()
                    )
                }
                .addOnFailureListener {
                    userDocRef.set(
                        mapOf(
                            "name" to resolved,
                            "displayName" to resolved,
                            "email" to email,
                            "fcmToken" to token,
                            "role" to role
                        ),
                        SetOptions.merge()
                    )
                }
        }
    }
}
