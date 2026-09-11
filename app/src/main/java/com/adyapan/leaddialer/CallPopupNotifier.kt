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


object CallPopupNotifier {

    private const val TAG             = "CallPopupNotifier"
    private const val CHANNEL_ID      = "call_popup_channel"
    private const val CHANNEL_NAME    = "Call Status Popup"
    private const val NOTIFICATION_ID = 7777

    private const val PREFS_NAME         = "call_popup_prefs_v2"
    private const val KEY_QUEUE           = "pending_calls_queue"
    private const val KEY_LAST_LAUNCH     = "last_direct_launch_ms"
    private const val RESHOW_COOLDOWN_MS  = 30_000L

    @Synchronized
    fun show(context: Context, record: CallRecord, calledAtStr: String) {
        try {
            val queue = getQueue(context)
            
            val isDuplicate = (0 until queue.length()).any { i ->
                val obj = queue.getJSONObject(i)
                obj.getString("phone") == record.phone && obj.getLong("calledAt") == record.calledAt
            }
            if (isDuplicate) {
                Log.d(TAG, "Duplicate call ignored: ${record.phone}")
                return
            }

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

            updateNotification(context)

            val activityIntent = buildActivityIntent(context, record, calledAtStr)
            tryDirectLaunch(context, activityIntent)

        } catch (e: Exception) {
            Log.e(TAG, "show() failed: ${e.message}", e)
        }
    }

    @Synchronized
    fun hasPending(context: Context): Boolean {
        return getQueue(context).length() > 0
    }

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

    @Synchronized
    fun popPending(context: Context) {
        try {
            val queue = getQueue(context)
            if (queue.length() > 0) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    queue.remove(0)
                } else {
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


    fun reshowIfPending(context: Context) {
        if (!hasPending(context)) return

        val lastLaunch = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_LAUNCH, 0L)
        val elapsed = System.currentTimeMillis() - lastLaunch
        if (elapsed < RESHOW_COOLDOWN_MS) {
            Log.d(TAG, "reshowIfPending: skipped — launched ${elapsed}ms ago (cooldown ${RESHOW_COOLDOWN_MS}ms)")
            return
        }

        tryDirectLaunch(context, buildActivityIntent(context))
    }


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

    private fun buildActivityIntent(context: Context, record: CallRecord? = null, calledAtStr: String = ""): Intent {
        return Intent(context, CallPopupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (record != null) putExtra("call_record", record)
            if (calledAtStr.isNotBlank()) putExtra("called_at_str", calledAtStr)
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
        val contentPi = PendingIntent.getActivity(context, NOTIFICATION_ID, activityIntent, flags)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            // setFullScreenIntent removed — popup uses SYSTEM_ALERT_WINDOW instead
            // This removes the "Send full-screen notifications" entry from Android 14+ Settings
            .setContentIntent(contentPi)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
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
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_LAUNCH, System.currentTimeMillis()).apply()
            Log.d(TAG, "Direct activity launch succeeded")
        } catch (e: Exception) {

            Log.d(TAG, "Background launch blocked — notification will handle it: ${e.message}")
        }
    }
}
