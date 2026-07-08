package com.adyapan.leaddialer

import android.content.Context
import android.util.Log
import com.android.volley.Request
import com.android.volley.toolbox.JsonObjectRequest
import com.android.volley.toolbox.Volley
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object GasNotificationSender {

    private const val TAG = "GasNotificationSender"

    /**
     * Compute HMAC-SHA256 signature for Google Apps Script security verification.
     */
    private fun computeHmacSignature(body: String): String {
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            val secretKey = SecretKeySpec(
                BuildConfig.GAS_SECRET_TOKEN.toByteArray(Charsets.UTF_8), 
                "HmacSHA256"
            )
            mac.init(secretKey)
            mac.doFinal(body.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            Log.e(TAG, "HMAC computation failed: ${e.message}")
            ""
        }
    }

    fun sendNotification(
        context: Context,
        token: String,
        title: String,
        body: String
    ) {
        try {
            val url = BuildConfig.GAS_NOTIFY_URL.ifBlank {
                "https://script.google.com/macros/s/AKfycbxdo6J3g_i3JXcX6MkSSIBoQyDniqOc6_0tpC8GZ4wwtCV-EIzLnoHdowu0e3GvRAVIHA/exec"
            }

            val json = JSONObject()
            json.put("token", token)
            json.put("title", title)
            json.put("body", body)

            val jsonStr = json.toString()
            val signature = computeHmacSignature(jsonStr)

            val request = object : JsonObjectRequest(
                Request.Method.POST,
                url,
                json,
                {
                    Log.d("GAS_NOTIFICATION", "Success")
                },
                { error ->
                    Log.e("GAS_NOTIFICATION", "Failed: ${error.message}")
                }
            ) {
                override fun getHeaders(): Map<String, String> {
                    val headers = HashMap<String, String>()
                    headers["X-Auth-Token"] = signature
                    headers["Content-Type"] = "application/json"
                    return headers
                }
            }

            Volley.newRequestQueue(context).add(request)
        } catch(t: Throwable) {
            t.printStackTrace()
        }
    }
}