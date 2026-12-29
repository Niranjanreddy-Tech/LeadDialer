package com.adyapan.leaddialer

import android.util.Log
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import java.util.Locale

/**
 * Centralized Firebase Remote Config manager for attendance timing rules.
 *
 * Firebase Console parameters (Client):
 * - attendance_start_time   (String, e.g. "11:15")
 * - attendance_cutoff_time  (String, e.g. "11:15")
 * - attendance_grace_period (Number, minutes, e.g. 0)
 * - half_day_time           (String, e.g. "13:00")
 * - late_marking_enabled    (Boolean, e.g. true)
 */
object RemoteConfigManager {

    private const val TAG = "RemoteConfigManager"

    const val KEY_ATTENDANCE_START_TIME = "attendance_start_time"
    const val KEY_ATTENDANCE_CUTOFF_TIME = "attendance_cutoff_time"
    const val KEY_ATTENDANCE_GRACE_PERIOD = "attendance_grace_period"
    const val KEY_HALF_DAY_TIME = "half_day_time"
    const val KEY_LATE_MARKING_ENABLED = "late_marking_enabled"

    private const val DEFAULT_START_TIME = "11:15"
    private const val DEFAULT_CUTOFF_TIME = "11:15"
    private const val DEFAULT_GRACE_PERIOD_MINUTES = 0L
    private const val DEFAULT_HALF_DAY_TIME = "13:00"
    private const val DEFAULT_LATE_MARKING_ENABLED = true

    private const val DEFAULT_CUTOFF_SECONDS = 11 * 3600 + 15 * 60   // 11:15:00
    private const val DEFAULT_HALF_DAY_SECONDS = 13 * 3600            // 13:00:00

    @Volatile
    private var initialized = false

    private val remoteConfig: FirebaseRemoteConfig
        get() = FirebaseRemoteConfig.getInstance()

    /**
     * Configure Remote Config settings, fallback defaults, and trigger an initial fetch.
     */
    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            try {
                val config = remoteConfig
                val settings = FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(if (BuildConfig.DEBUG) 0L else 3600L)
                    .build()
                config.setConfigSettingsAsync(settings)
                config.setDefaultsAsync(
                    mapOf(
                        KEY_ATTENDANCE_START_TIME to DEFAULT_START_TIME,
                        KEY_ATTENDANCE_CUTOFF_TIME to DEFAULT_CUTOFF_TIME,
                        KEY_ATTENDANCE_GRACE_PERIOD to DEFAULT_GRACE_PERIOD_MINUTES,
                        KEY_HALF_DAY_TIME to DEFAULT_HALF_DAY_TIME,
                        KEY_LATE_MARKING_ENABLED to DEFAULT_LATE_MARKING_ENABLED
                    )
                )
                initialized = true
                refresh()
            } catch (e: Exception) {
                Log.e(TAG, "Remote Config init failed: ${e.message}", e)
            }
        }
    }

    /**
     * Fetch and activate the latest Remote Config values asynchronously.
     */
    fun refresh(onComplete: ((Boolean) -> Unit)? = null) {
        try {
            remoteConfig.fetchAndActivate()
                .addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        Log.d(
                            TAG,
                            "Remote Config activated (updated=${task.result}): " +
                                "start=${getAttendanceStartTime()}, " +
                                "cutoff=${getAttendanceCutoffTime()}, " +
                                "grace=${getGracePeriodMinutes()}m, " +
                                "halfDay=${getHalfDayTime()}, " +
                                "lateEnabled=${isLateMarkingEnabled()}"
                        )
                        onComplete?.invoke(true)
                    } else {
                        Log.w(TAG, "Remote Config fetch failed: ${task.exception?.message}")
                        onComplete?.invoke(false)
                    }
                }
        } catch (e: Exception) {
            Log.e(TAG, "Remote Config refresh error: ${e.message}", e)
            onComplete?.invoke(false)
        }
    }

    fun getAttendanceStartTime(): String =
        safeGetString(KEY_ATTENDANCE_START_TIME, DEFAULT_START_TIME)

    fun getAttendanceCutoffTime(): String = try {
        val cutoffValue = remoteConfig.getValue(KEY_ATTENDANCE_CUTOFF_TIME)
        if (cutoffValue.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
            cutoffValue.asString().trim().ifEmpty { getAttendanceStartTime() }
        } else {
            getAttendanceStartTime()
        }
    } catch (e: Exception) {
        getAttendanceStartTime()
    }

    fun getGracePeriodMinutes(): Int = try {
        remoteConfig.getLong(KEY_ATTENDANCE_GRACE_PERIOD).toInt().coerceAtLeast(0)
    } catch (e: Exception) {
        DEFAULT_GRACE_PERIOD_MINUTES.toInt()
    }

    fun getHalfDayTime(): String =
        safeGetString(KEY_HALF_DAY_TIME, DEFAULT_HALF_DAY_TIME)

    fun isLateMarkingEnabled(): Boolean = try {
        remoteConfig.getBoolean(KEY_LATE_MARKING_ENABLED)
    } catch (e: Exception) {
        DEFAULT_LATE_MARKING_ENABLED
    }

    fun getCutoffSeconds(): Int =
        parseTimeToSeconds(getAttendanceCutoffTime(), DEFAULT_CUTOFF_SECONDS)

    fun getGraceEndSeconds(): Int =
        getCutoffSeconds() + (getGracePeriodMinutes() * 60)

    fun getHalfDaySeconds(): Int =
        parseTimeToSeconds(getHalfDayTime(), DEFAULT_HALF_DAY_SECONDS)

    /**
     * Determine attendance status ("Present", "Late", or "Half Day") for a "HH:mm" or "HH:mm:ss" time.
     *
     * Rules:
     * 1. <= attendance_cutoff_time -> "Present"
     * 2. >  half_day_time          -> "Half Day"
     * 3. <= cutoff + grace_period  -> "Present"
     * 4. late_marking_enabled      -> "Late", otherwise "Present"
     */
    fun determineAttendanceStatus(timeStr: String): String {
        val totalSeconds = parseTimeToSeconds(timeStr, -1)
        if (totalSeconds < 0) return "Present"

        val cutoffSeconds = getCutoffSeconds()
        val graceEndSeconds = getGraceEndSeconds()
        val halfDaySeconds = getHalfDaySeconds()

        return when {
            totalSeconds <= cutoffSeconds -> "Present"
            totalSeconds > halfDaySeconds -> "Half Day"
            totalSeconds <= graceEndSeconds -> "Present"
            isLateMarkingEnabled() -> "Late"
            else -> "Present"
        }
    }

    /**
     * Check whether the given 24-hour clock time counts as Late under Remote Config.
     */
    fun isLate(hour: Int, minute: Int, second: Int = 0): Boolean {
        if (!isLateMarkingEnabled()) return false
        val totalSeconds = hour * 3600 + minute * 60 + second
        return totalSeconds > getGraceEndSeconds()
    }

    /**
     * Returns the grace-end cutoff formatted as 12-hour time (e.g. "11:30 AM").
     */
    fun getLateThresholdDisplayTime(): String {
        val clamped = getGraceEndSeconds().coerceIn(0, 86399)
        val totalMinutes = clamped / 60
        val hour24 = totalMinutes / 60
        val minute = totalMinutes % 60
        val amPm = if (hour24 >= 12) "PM" else "AM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return String.format(Locale.US, "%d:%02d %s", hour12, minute, amPm)
    }

    private fun safeGetString(key: String, fallback: String): String = try {
        remoteConfig.getString(key).trim().ifEmpty { fallback }
    } catch (e: Exception) {
        fallback
    }

    private fun parseTimeToSeconds(timeStr: String, fallbackSeconds: Int): Int {
        val cleaned = timeStr.trim()
        if (cleaned.isEmpty()) return fallbackSeconds
        return try {
            val parts = cleaned.split(":")
            if (parts.size < 2) return fallbackSeconds
            val h = parts[0].trim().toInt()
            val m = parts[1].trim().toInt()
            val s = if (parts.size > 2) parts[2].trim().toInt() else 0
            if (h !in 0..23 || m !in 0..59 || s !in 0..59) return fallbackSeconds
            h * 3600 + m * 60 + s
        } catch (e: Exception) {
            fallbackSeconds
        }
    }
}
