package com.adyapan.leaddialer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * CallPopupNotifier — Manages a FIFO queue of pending calls waiting for a status update.
 *
 * This prevents the issue where making/receiving Call #2 before marking Call #1
 * overwrites the pending call state. Now, calls are queued, and the popup activity
 * will display them one after another until the queue is empty.
 */
object CallPopupNotifier {

    private const val TAG             = "CallPopupNotifier"
    private const val CHANNEL_ID      = "call_popup_channel"
    private const val CHANNEL_NAME    = "Call Status Popup"
    private const val NOTIFICATION_ID = 7777

    private const val PREFS_NAME  = "call_popup_prefs_v2"
    private const val KEY_QUEUE   = "pending_calls_queue"

    // ─────────────────────────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────────────────────────

    /** Add a new call to the pending queue and post/update the persistent notification. */
    @Synchronized
    fun show(context: Context, record: CallRecord, calledAtStr: String) {
        try {
            val queue = getQueue(context)
            
            // Check for duplicates (same phone and timestamp) to avoid double queuing
            val isDuplicate = (0 until queue.length()).any { i ->
                val obj = queue.getJSONObject(i)
                obj.getString("phone") == record.phone && obj.getLong("calledAt") == record.calledAt
            }
            if (isDuplicate) {
                Log.d(TAG, "Duplicate call ignored: ${record.phone}")
                return
            }

            // Append to queue
            val callJson = JSONObject().apply {
                put("phone",       record.phone)
                put("name",        record.name)
                put("duration",    record.duration)
                put("calledAt",    record.calledAt)
                put("calledAtStr", calledAtStr)
            }
            queue.put(callJson)
            saveQueue(context, queue)

            Log.d(TAG, "Queued call. Queue size: ${queue.length()}")

            // Update Notification and trigger activity
            updateNotification(context)

            // Trigger CallPopupActivity
            val activityIntent = buildActivityIntent(context)
            tryDirectLaunch(context, activityIntent)

        } catch (e: Exception) {
            Log.e(TAG, "show() failed: ${e.message}", e)
        }
    }

    /** Returns true if there is at least one call waiting for a status update. */
    @Synchronized
    fun hasPending(context: Context): Boolean {
        return getQueue(context).length() > 0
    }

    /** Returns the next CallRecord in the queue (without removing it). */
    @Synchronized
    fun getNextPending(context: Context): Pair<CallRecord, String>? {
        val queue = getQueue(context)
        if (queue.length() == 0) return null
        try {
            val obj = queue.getJSONObject(0)
            val record = CallRecord(
                phone    = obj.getString("phone"),
                name     = obj.getString("name"),
                duration = obj.getLong("duration"),
                calledAt = obj.getLong("calledAt"),
                status   = "Pending"
            )
            val calledAtStr = obj.optString("calledAtStr", "")
            return Pair(record, calledAtStr)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse next pending: ${e.message}")
            return null
        }
    }

    /** Removes the oldest pending call from the queue (call this after status is saved). */
    @Synchronized
    fun popPending(context: Context) {
        try {
            val queue = getQueue(context)
            if (queue.length() > 0) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    queue.remove(0)
                } else {
                    // Fallback for extremely old Android APIs
                    val newQueue = JSONArray()
                    for (i in 1 until queue.length()) {
                        newQueue.put(queue.get(i))
                    }
                    saveQueue(context, newQueue)
                    updateNotification(context)
                    return
                }
                saveQueue(context, queue)
                Log.d(TAG, "Popped call. Remaining queue size: ${queue.length()}")
            }
            updateNotification(context)
        } catch (e: Exception) {
            Log.e(TAG, "popPending() failed: ${e.message}")
        }
    }

    /** Trigger the CallPopupActivity for the next pending call. */
    fun reshowIfPending(context: Context) {
        if (hasPending(context)) {
            tryDirectLaunch(context, buildActivityIntent(context))
        }
    }

    // ── Internal Helpers ──────────────────────────────────────────────────────

    private fun getQueue(context: Context): JSONArray {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val jsonStr = prefs.getString(KEY_QUEUE, "[]") ?: "[]"
        return try {
            JSONArray(jsonStr)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun saveQueue(context: Context, queue: JSONArray) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUEUE, queue.toString())
            .apply()
    }

    private fun buildActivityIntent(context: Context): Intent {
        return Intent(context, CallPopupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
    }

    private fun updateNotification(context: Context) {
        val queue = getQueue(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        
        if (queue.length() == 0) {
            nm.cancel(NOTIFICATION_ID)
            return
        }

        ensureChannel(context)

        // Show different message based on queue size
        val count = queue.length()
        val title = if (count == 1) "⚠️ Update Call Status" else "⚠️ $count Calls Pending Status Update"
        
        val firstObj = queue.getJSONObject(0)
        val name = firstObj.optString("name", "")
        val phone = firstObj.optString("phone", "")
        val duration = firstObj.optLong("duration", 0L)
        val text = "${if (name.isBlank()) phone else name} • ${CallManager.formatDuration(duration)}"

        val activityIntent = buildActivityIntent(context)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val fullScreenPi = PendingIntent.getActivity(context, NOTIFICATION_ID, activityIntent, flags)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPi, true)
            .setContentIntent(fullScreenPi)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Always recreate channel to ensure settings are up to date
        val ch = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shows pending call status popups"
            enableLights(true)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 300, 200, 300)
            setShowBadge(true)
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(ch)
    }

    private fun tryDirectLaunch(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
            Log.d(TAG, "Direct activity launch succeeded")
        } catch (e: Exception) {
            // Android 10+ blocks background activity launch — that's OK.
            // The notification (with full-screen intent) is already posted above.
            // Employee will see it in status bar and can tap to open the popup.
            // The call RECORD is already saved in DB before this point — so even
            // if employee never taps the notification, the record exists with
            // correct duration (WorkManager ensures this within 1 minute).
            Log.d(TAG, "Background launch blocked — notification will handle it: ${e.message}")
        }
    }
}
