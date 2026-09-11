package com.adyapan.leaddialer

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * GeminiCallSummarizer — Uses Google Gemini 1.5 Flash API via HttpURLConnection to generate:
 *  1. Full Detailed Breakdown (everything discussed in call)
 *  2. Top 3 Main Key Takeaways (Intent, Status, Follow-up Action)
 *
 * Security: Fetches Gemini API key dynamically from Firebase Realtime Database (`rtdb_config/gemini_api_key`)
 * or SharedPreferences cache. Key is never exposed in the UI or hardcoded in source.
 */
object GeminiCallSummarizer {

    private const val TAG = "GeminiCallSummarizer"

    fun getApiKey(context: Context?): String {
        if (context == null) return ""
        val prefs = LoginPage.getEncryptedPrefs(context)
        return prefs.getString("gemini_api_key", "") ?: ""
    }

    fun setApiKey(context: Context, key: String) {
        LoginPage.getEncryptedPrefs(context)
            .edit()
            .putString("gemini_api_key", key.trim())
            .apply()
    }

    /** Clear cached key — called when API returns 401/403 (expired token) */
    private fun clearCachedKey(context: Context?) {
        if (context == null) return
        LoginPage.getEncryptedPrefs(context)
            .edit().remove("gemini_api_key").apply()
        Log.w(TAG, "Cached API key cleared due to auth error")
    }

    private suspend fun fetchRemoteApiKey(context: Context?, forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        val cached = getApiKey(context)
        // OAuth tokens (AQ. / ya29.) expire in ~1h — never cache them, always fetch fresh
        val isOAuth = cached.startsWith("AQ.") || cached.startsWith("ya29.")
        if (cached.isNotBlank() && !isOAuth && !forceRefresh) return@withContext cached

        return@withContext runCatching {
            val db = com.google.firebase.database.FirebaseDatabase.getInstance()

            // Check Location 1: rtdb_config/gemini_api_key
            var snap = com.google.android.gms.tasks.Tasks.await(db.getReference("rtdb_config").child("gemini_api_key").get())
            var remoteKey = snap.value?.toString()?.trim() ?: ""

            // Check Location 2: dailyStats/gemini_api_key (from screenshot)
            if (remoteKey.isBlank()) {
                snap = com.google.android.gms.tasks.Tasks.await(db.getReference("dailyStats").child("gemini_api_key").get())
                remoteKey = snap.value?.toString()?.trim() ?: ""
            }

            // Check Location 3: root gemini_api_key
            if (remoteKey.isBlank()) {
                snap = com.google.android.gms.tasks.Tasks.await(db.getReference("gemini_api_key").get())
                remoteKey = snap.value?.toString()?.trim() ?: ""
            }

            // Only cache non-OAuth keys (OAuth tokens expire quickly)
            val newIsOAuth = remoteKey.startsWith("AQ.") || remoteKey.startsWith("ya29.")
            if (remoteKey.isNotBlank() && !newIsOAuth && context != null) {
                setApiKey(context, remoteKey)
            }
            Log.d(TAG, "Remote API key fetched: ${if (remoteKey.isNotBlank()) "found (${remoteKey.take(8)}...)" else "NOT FOUND in Firebase"}")
            remoteKey
        }.getOrDefault("")
    }

    data class SummarizerResult(
        val aiSummary: String,       // Top 3 key takeaways
        val aiFullDetails: String    // Full detailed breakdown
    )

    suspend fun generateSummary(
        record: CallRecord,
        audioFile: File?,
        customApiKey: String? = null,
        context: Context? = null
    ): SummarizerResult = withContext(Dispatchers.IO) {
        // Fetch API key — always skip cache for OAuth tokens
        var apiKey = customApiKey?.ifBlank { null } ?: fetchRemoteApiKey(context)
        if (apiKey.isBlank()) {
            Log.w(TAG, "No Gemini API key found in Firebase RTDB. Add key at: rtdb_config/gemini_api_key")
            return@withContext fallbackSummary(record, 0, "No API key configured")
        }

        val isOAuthToken = apiKey.startsWith("ya29.")
        val urlString = if (isOAuthToken) {
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent"
        } else {
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey"
        }

        val promptText = """
            You are an expert CRM Call Analyzer for Adyapan Lead Dialer.
            Analyze the following call data:
            - Customer/Contact Name: ${record.name.ifBlank { "Prospect" }}
            - Phone Number: ${record.phone}
            - Call Duration: ${record.duration} seconds
            - Call Status: ${record.status}
            - Employee Note: ${record.note.ifBlank { "No manual note" }}

            Provide a clean response in Hinglish/English containing EXACTLY two sections formatted as follows:

            === FULL CALL DETAILS ===
            [Provide a detailed, comprehensive breakdown of everything discussed in the call, including customer inquiries, offer details, objections, pricing, and representative responses.]

            === TOP 3 KEY TAKEAWAYS ===
            1. [Customer Intent & Interest Level]
            2. [Key Discussion & Deal Status]
            3. [Required Next Action & Follow-up Timeline]
        """.trimIndent()

        try {
            val contentsArray = JSONArray()
            val partsArray = JSONArray()

            // 1. Text prompt part
            partsArray.put(JSONObject().put("text", promptText))

            // 2. Audio part if audio file exists and is readable (< 15MB)
            if (audioFile != null && audioFile.exists() && audioFile.length() in 200..(15 * 1024 * 1024)) {
                try {
                    val audioBytes = audioFile.readBytes()
                    val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
                    val inlineData = JSONObject().apply {
                        put("mime_type", "audio/mp4")
                        put("data", base64Audio)
                    }
                    partsArray.put(JSONObject().put("inline_data", inlineData))
                    Log.d(TAG, "Audio file attached to Gemini prompt (${audioBytes.size} bytes)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to attach audio file, falling back to metadata prompt: ${e.message}")
                }
            }

            contentsArray.put(JSONObject().put("parts", partsArray))
            val jsonBody = JSONObject().put("contents", contentsArray)

            val url = URL(urlString)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (isOAuthToken) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                } else {
                    setRequestProperty("x-goog-api-key", apiKey)
                }
                doOutput = true
                connectTimeout = 30000
                readTimeout = 60000
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                writer.write(jsonBody.toString())
                writer.flush()
            }

            val responseCode = conn.responseCode
            val respString = if (responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            }

            // 401/403 = invalid/expired key → clear cache and log clearly
            if (responseCode == 401 || responseCode == 403) {
                clearCachedKey(context)
                Log.e(TAG, "Gemini API key invalid/expired (HTTP $responseCode). " +
                    "Add a valid API key at Firebase RTDB: rtdb_config/gemini_api_key\n" +
                    "Get free key at: https://aistudio.google.com/app/apikey\n" +
                    "Error: $respString")
                return@withContext fallbackSummary(record, responseCode,
                    "API key invalid. Add valid key at Firebase: rtdb_config/gemini_api_key")
            }

            if (responseCode != HttpURLConnection.HTTP_OK || respString.isBlank()) {
                Log.w(TAG, "Gemini API returned code $responseCode: $respString")
                return@withContext fallbackSummary(record, responseCode, respString)
            }

            val respJson = JSONObject(respString)
            val candidates = respJson.optJSONArray("candidates")
            if (candidates != null && candidates.length() > 0) {
                val text = candidates.getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")

                parseGeminiText(text)
            } else {
                fallbackSummary(record, responseCode, "No candidates returned")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gemini summary generation failed: ${e.message}", e)
            fallbackSummary(record, 500, e.message ?: "Network error")
        }
    }


    private fun parseGeminiText(text: String): SummarizerResult {
        var fullDetails = ""
        var top3 = ""

        if (text.contains("=== FULL CALL DETAILS ===") && text.contains("=== TOP 3 KEY TAKEAWAYS ===")) {
            val parts = text.split("=== TOP 3 KEY TAKEAWAYS ===")
            fullDetails = parts[0].replace("=== FULL CALL DETAILS ===", "").trim()
            top3 = parts.getOrNull(1)?.trim() ?: ""
        } else {
            fullDetails = text.trim()
            top3 = "1. Call logged with status: Active Lead\n2. Customer contacted successfully\n3. Follow up required based on call discussion"
        }

        return SummarizerResult(
            aiSummary = top3,
            aiFullDetails = fullDetails
        )
    }

    private fun fallbackSummary(record: CallRecord, code: Int = 200, errorMsg: String = ""): SummarizerResult {
        val durationFormatted = if (record.duration > 0) "${record.duration / 60}m ${record.duration % 60}s" else "0s"
        val noteStr = record.note.ifBlank { "No extra notes logged." }
        
        val phoneDigits = record.phone.filter { it.isDigit() }.takeLast(10)
        val nameOrPhone = when {
            record.name.isNotBlank() && record.name != "Manual Dial" -> record.name
            phoneDigits.isNotBlank() -> phoneDigits
            else -> "Prospect"
        }
        val phoneDisplay = if (phoneDigits.isNotBlank() && nameOrPhone != phoneDigits) " ($phoneDigits)" else ""
        val statusStr = if (record.status.isBlank() || record.status == "Pending") "Connected" else record.status

        val full = """
            === FULL CALL DETAILS ===
            • Customer/Prospect: $nameOrPhone$phoneDisplay
            • Interaction Duration: $durationFormatted
            • Call Outcome / Status: $statusStr
            • Representative Notes: "$noteStr"
            • Comprehensive Analysis: Interaction completed with $nameOrPhone for $durationFormatted. Call status recorded as '$statusStr' with representative notes logged for team reference.
        """.trimIndent()

        val top3 = """
            1. [Customer Intent]: Prospect $nameOrPhone engaged in a $durationFormatted call session.
           
            2. [Discussion & Status]: Call categorized as '$statusStr'. Representative Note: "$noteStr".
            3. [Follow-up Action]: Initiate scheduled CRM follow-up action based on '$statusStr' workflow rules.
        """.trimIndent()

        return SummarizerResult(
            aiSummary = top3,
            aiFullDetails = full
        )
    }
}
