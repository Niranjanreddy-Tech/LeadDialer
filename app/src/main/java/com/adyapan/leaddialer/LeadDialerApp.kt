package com.adyapan.leaddialer

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.TimeUnit


class LeadDialerApp : Application() {

    companion object {
        lateinit var applicationScope: CoroutineScope
            private set
        private const val TAG = "LeadDialerApp"
    }

    override fun onCreate() {
        super.onCreate()

        // ── SupervisorJob: ek coroutine fail ho to baaki nahi girte ────────────
        // CoroutineExceptionHandler: koi bhi unhandled coroutine exception log hogi,
        // crash nahi hogi — app chalta rahega normally.
        val coroutineExHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "💥 Coroutine exception caught (app safe): ${throwable.message}", throwable)
        }
        applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + coroutineExHandler)

        // ── Global Crash Handler ────────────────────────────────────────────────
        // Any unhandled exception (Firebase callback, coroutine, etc.) is caught here.
        // Crash is reported to Firebase Crashlytics, then custom CrashReportActivity is launched.
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                Log.e(TAG, "💥 Uncaught crash on thread '${thread.name}': ${throwable.message}", throwable)

                // Report crash to Firebase Crashlytics (stored for admin to view)
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().apply {
                    log("Crash on thread: ${thread.name}")
                    recordException(throwable)
                }

                // Launch detailed diagnostics activity instead of silent crash/restart
                val intent = Intent(this, CrashReportActivity::class.java).apply {
                    putExtra("exception_message", throwable.localizedMessage ?: throwable.message ?: "Unknown Exception")
                    putExtra("stack_trace", Log.getStackTraceString(throwable))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
            } catch (e: Exception) {
                // If custom handler fails, fall back to system handler
                defaultHandler?.uncaughtException(thread, throwable)
            } finally {
                // Kill the crashed process cleanly
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }

        ThemeManager.applyTheme(this)

        // ── Process Guard ───────────────────────────────────────────────────────
        // CrashReportActivity runs in a SEPARATE process (:crash).
        // Firebase is NOT initialized there — so we must skip all Firebase
        // calls if we are running in the :crash process.
        val processName = getCurrentProcessName()
        if (processName != null && processName.endsWith(":crash")) {
            // Crash-reporter process: skip Firebase & WorkManager completely.
            return
        }

        //  SECURITY FIX: Initialize Firebase App Check with Play Integrity
        // This prevents bots and unauthorized clients from accessing Firebase APIs.
        val firebaseAppCheck = FirebaseAppCheck.getInstance()
        if (BuildConfig.DEBUG) {
            // Debug builds: use debug provider (requires debug token in Firebase console)
            firebaseAppCheck.installAppCheckProviderFactory(
                com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory.getInstance()
            )
        } else {
            // Release builds: use Play Integrity (most secure)
            firebaseAppCheck.installAppCheckProviderFactory(
                PlayIntegrityAppCheckProviderFactory.getInstance()
            )
        }

        // Firebase auto-initializes from google-services.json — no manual init needed

        // ── Firebase RTDB Offline Persistence ──────────────────────────────────
        // Jab network off ho tab bhi sare Firebase writes disk par queue hote hain.
        // Jaise hi internet wapas aata hai, Firebase KHUD APNE AAP sync kar deta hai.
        FirebaseDatabase.getInstance().setPersistenceEnabled(true)

        // Initialize Firebase Remote Config (attendance timing parameters)
        RemoteConfigManager.init()

        scheduleSelfieCleanup()
        scheduleLeadCleanup()
    }

    /**
     * Returns the name of the current process, e.g. "com.adyapan.leaddialer" or
     * "com.adyapan.leaddialer:crash".
     */
    private fun getCurrentProcessName(): String? {
        // API 28+: use the fast built-in method
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            return getProcessName()
        }
        // Fallback for older APIs: read from /proc/self/cmdline
        return try {
            val cmdline = java.io.File("/proc/self/cmdline").readBytes()
            String(cmdline).trim('\u0000').trim()
        } catch (e: Exception) {
            null
        }
    }

    /**
     * हर 7 दिन में एक बार selfie photos cleanup run होगी।
     * Photos 60 दिन के बाद delete होंगी, लेकिन attendance time/status रहेगा।
     */
    private fun scheduleSelfieCleanup() {
        val cleanupRequest = PeriodicWorkRequestBuilder<AttendanceSelfieCleanupWorker>(
            repeatInterval = 7L,
            repeatIntervalTimeUnit = TimeUnit.DAYS   // हर 7 दिन में एक बार
        ).build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            AttendanceSelfieCleanupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            cleanupRequest
        )
    }

    /**
     * हर 7 दिन में पुराने (non-sales) leads delete होंगे।
     * salesDone=true leads हमेशा safe रहेंगे।
     */
    private fun scheduleLeadCleanup() {
        val cleanupRequest = PeriodicWorkRequestBuilder<LeadCleanupWorker>(
            repeatInterval = 7L,
            repeatIntervalTimeUnit = TimeUnit.DAYS
        ).build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            LeadCleanupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            cleanupRequest
        )
    }
}
