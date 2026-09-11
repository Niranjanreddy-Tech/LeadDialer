package com.adyapan.leaddialer

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.animation.AnimationUtils
import android.view.animation.ScaleAnimation
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.widget.ImageView
import android.widget.LinearLayout
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class SplashActivity : AppCompatActivity() {

    private var routeReady = false
    private var splashEnded = false

    private var isAdminUser = false
    private var isHRUser = false
    private var isLoggedIn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        //  Root Detection
        if (isRooted()) {

            Toast.makeText(
                this,
                "Security policy prevents app usage on rooted devices",
                Toast.LENGTH_LONG
            ).show()

            finish()
            return
        }

        setContentView(R.layout.activity_splash)

        //  Entrance Animations
        playEntranceAnimations()

        lifecycleScope.launch {

            //  Device Validation
            val deviceValid = validateActiveDevice()
            if (!deviceValid) return@launch

            if (FirebaseAuth.getInstance().currentUser != null) {
                updateFcmToken()
            }

            //  Admin Check
            checkAdminStatus()
        }

        Handler(Looper.getMainLooper()).postDelayed({

            splashEnded = true
            tryNavigate()

        }, 800)
    }

    //  Smooth Entrance Animations
    private fun playEntranceAnimations() {
        val mascot = findViewById<ImageView>(R.id.splashMascot)
        val glow = findViewById<ImageView>(R.id.glowBehind)
        val brandGroup = findViewById<LinearLayout>(R.id.brandGroup)
        val bottomGroup = findViewById<LinearLayout>(R.id.bottomGroup)
        val dot1 = findViewById<View>(R.id.dot1)
        val dot2 = findViewById<View>(R.id.dot2)
        val dot3 = findViewById<View>(R.id.dot3)
        val logoCard = findViewById<View>(R.id.logoCard)
        val tvTitle = findViewById<View>(R.id.tvTitle)
        val tvSubtitle = findViewById<View>(R.id.tvSubtitle)

        val fadeInUpBottom = AnimationUtils.loadAnimation(this, R.anim.fade_in_up).also {
            it.startOffset = 600
        }

        // Glow fade in — warm pulse behind mascot
        glow.alpha = 0f
        glow.animate().alpha(0.85f).setDuration(900).setStartDelay(100).start()

        // LogoCard: fade + scale in smoothly
        logoCard.alpha = 0f
        logoCard.scaleX = 0.6f
        logoCard.scaleY = 0.6f
        logoCard.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(800)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
            .start()

        // Mascot: fade + scale in smoothly
        mascot.alpha = 0f
        mascot.scaleX = 0.85f
        mascot.scaleY = 0.85f
        mascot.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(700)
            .setStartDelay(80)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.1f))
            .start()

        // Mascot: vertical float animation
        val floatAnim = android.animation.ObjectAnimator.ofFloat(mascot, "translationY", -15f, 15f).apply {
            duration = 2500
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        }
        floatAnim.start()

        // Title: slide from left + overshoot
        tvTitle.alpha = 0f
        tvTitle.translationX = -200f
        tvTitle.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(800)
            .setStartDelay(200)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
            .start()

        // Subtitle: slide from right + overshoot
        tvSubtitle.alpha = 0f
        tvSubtitle.translationX = 200f
        tvSubtitle.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(800)
            .setStartDelay(400)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
            .start()

        // Bottom group fade up
        bottomGroup.startAnimation(fadeInUpBottom)

        // Staggered dot pulse
        animateDotPulse(dot1, 0)
        animateDotPulse(dot2, 250)
        animateDotPulse(dot3, 500)
    }

    private fun animateDotPulse(dot: View, delayMs: Long) {
        val pulse = AlphaAnimation(0.2f, 1.0f).apply {
            duration = 600
            startOffset = delayMs
            repeatMode = Animation.REVERSE
            repeatCount = Animation.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        }
        dot.startAnimation(pulse)
    }

    //  Enhanced Root Detection — All Android Versions
    private fun isRooted(): Boolean {

        // Check 1: su binary in common root paths
        val suPaths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/su",
            "/data/local/xbin/su", "/data/local/bin/su", "/data/local/su",
            "/system/bin/.ext/.su", "/system/usr/we-need-root/su-backup"
        )
        if (suPaths.any { File(it).exists() }) return true

        // Check 2: Root app APKs on filesystem
        val rootApps = listOf(
            "/system/app/Superuser.apk", "/system/app/SuperSU.apk",
            "/system/app/Magisk.apk", "/data/app/com.topjohnwu.magisk",
            "/system/app/KingRoot.apk", "/system/app/kinguser.apk"
        )
        if (rootApps.any { File(it).exists() }) return true

        // Check 3: Test-keys build tag (custom ROM / rooted device)
        if (android.os.Build.TAGS != null &&
            android.os.Build.TAGS.contains("test-keys")) return true

        // Check 4: Magisk package installed
        // Fixed for Android 11+ — requires <queries> entry in AndroidManifest.xml
        try {
            packageManager.getPackageInfo("com.topjohnwu.magisk", 0)
            return true
        } catch (_: PackageManager.NameNotFoundException) { }

        // Check 5: KingRoot / other root managers
        val rootPackages = listOf(
            "com.kingroot.kinguser", "com.koushikdutta.superuser",
            "eu.chainfire.supersu", "com.noshufou.android.su",
            "com.thirdparty.superuser", "com.yellowes.su"
        )
        for (pkg in rootPackages) {
            try {
                packageManager.getPackageInfo(pkg, 0)
                return true
            } catch (_: PackageManager.NameNotFoundException) { }
        }

        // Check 6: `which su` shell command — with 1s timeout so it never hangs
        try {
            val process = Runtime.getRuntime().exec(arrayOf("/system/xbin/which", "su"))
            val finished = process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)
            if (finished) {
                val reader = java.io.BufferedReader(
                    java.io.InputStreamReader(process.inputStream)
                )
                if (reader.readLine() != null) return true
            }
            process.destroy()
        } catch (_: Exception) { }

        return false
    }

    //  One Device Login Validation
    private suspend fun validateActiveDevice(): Boolean {

        val user = FirebaseAuth.getInstance().currentUser ?: return true

        val currentDeviceId = try {
            com.google.firebase.installations.FirebaseInstallations.getInstance().id.await()
        } catch (e: Exception) {
            Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ANDROID_ID
            )
        }

        try {

            val firestore = FirebaseFirestore.getInstance()

            val doc = firestore
                .collection("users")
                .document(user.uid)
                .get()
                .await()

            val savedDeviceId = doc.getString("activeDeviceId")

            //  First Login
            if (savedDeviceId.isNullOrEmpty()) {

                firestore.collection("users")
                    .document(user.uid)
                    .set(
                        mapOf(
                            "activeDeviceId" to currentDeviceId
                        ),
                        com.google.firebase.firestore.SetOptions.merge()
                    )
                    .await()

                return true
            }

            //  Another Device Login
            if (savedDeviceId != currentDeviceId) {

                FirebaseAuth.getInstance().signOut()

                Toast.makeText(
                    this,
                    "Your account is active on another device",
                    Toast.LENGTH_LONG
                ).show()

                startActivity(
                    Intent(this, LoginPage::class.java)
                )

                finish()
                return false
            }

        } catch (e: Exception) {

            e.printStackTrace()
        }
        return true
    }

    //  Admin Check
    private suspend fun checkAdminStatus() {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            isLoggedIn = false
            routeReady = true
            withContext(Dispatchers.Main) { tryNavigate() }
            return
        }

        isLoggedIn = true

        val firestore = FirebaseFirestore.getInstance()

        //  5-second timeout so splash never hangs forever when offline.
        val doc = try {
            withTimeoutOrNull(2_000L) {
                firestore
                    .collection("admins")
                    .document(user.uid)
                    .get()
                    .await()
            }
        } catch (e: Exception) {
            null
        }

        isAdminUser = doc?.exists() ?: false
        FirestoreSource.setAdminStatus(isAdminUser)

        if (!isAdminUser) {
            var isHr = false
            val hrDoc = try {
                withTimeoutOrNull(2_000L) {
                    firestore
                        .collection("hrs")
                        .document(user.uid)
                        .get()
                        .await()
                }
            } catch (e: Exception) {
                null
            }

            if (hrDoc != null && hrDoc.exists()) {
                isHr = true
            } else {
                // Check users collection for role or designation
                val userDoc = try {
                    withTimeoutOrNull(2_000L) {
                        firestore
                            .collection("users")
                            .document(user.uid)
                            .get()
                            .await()
                    }
                } catch (e: Exception) {
                    null
                }
                val role = userDoc?.getString("role")?.lowercase() ?: ""
                val desig = userDoc?.getString("designation")?.lowercase() ?: ""
                if (role == "hr" || desig.contains("hr")) {
                    isHr = true
                } else {
                    // Fallback to cached SharedPreferences
                    val prefs = getSharedPreferences(CallManager.PREF_NAME, MODE_PRIVATE)
                    isHr = prefs.getBoolean("is_hr_user", false)
                }
            }

            isHRUser = isHr
            FirestoreSource.setHRStatus(isHRUser, this@SplashActivity)
        } else {
            isHRUser = false
            FirestoreSource.setHRStatus(false, this@SplashActivity)
        }

        routeReady = true
        withContext(Dispatchers.Main) { tryNavigate() }
    }

    @Synchronized
    private fun tryNavigate() {
        if (!splashEnded || !routeReady) return

        val pref = getSharedPreferences("app", MODE_PRIVATE)

        when {
            //  NOT LOGGED IN
            !isLoggedIn -> {
                startActivity(
                    Intent(this, LoginPage::class.java)
                )
            }

            //  ADMIN
            isAdminUser -> {
                startActivity(
                    Intent(this, AdminPanelActivity::class.java)
                )
            }

            //  HR
            isHRUser -> {
                startActivity(
                    Intent(this, HRPanelActivity::class.java)
                )
            }

            //  NORMAL USER
            else -> {
                startActivity(
                    Intent(this, MainActivity::class.java)
                )
            }
        }

        finish()
    }

    private fun updateFcmToken() {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        try {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    if (!token.isNullOrEmpty()) {
                        FirebaseFirestore.getInstance()
                            .collection("users")
                            .document(user.uid)
                            .update("fcmToken", token)
                            .addOnFailureListener {
                                FirebaseFirestore.getInstance()
                                    .collection("users")
                                    .document(user.uid)
                                    .set(mapOf("fcmToken" to token), com.google.firebase.firestore.SetOptions.merge())
                            }
                    }
                }
                .addOnFailureListener { e ->
                    android.util.Log.e("SplashActivity", "Failed to get FCM token: ${e.message}")
                }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}