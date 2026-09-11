package com.adyapan.leaddialer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object AnnouncementTranslator {

    private val TARGET_LANGUAGES = listOf("en", "hi", "mr", "ta", "te", "bn", "gu", "kn", "ml", "pa")

    /**
     * Translates [text] to [targetLang] using Google Translate GTX endpoint.
     */
    private suspend fun translateText(text: String, targetLang: String): String = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext text
        try {
            val encodedText = URLEncoder.encode(text, "UTF-8")
            val urlString = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$encodedText"
            val conn = URL(urlString).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")

            if (conn.responseCode == 200) {
                val response = conn.inputStream.bufferedReader().use { it.readText() }
                val jsonArray = JSONArray(response)
                val sentences = jsonArray.getJSONArray(0)
                val sb = StringBuilder()
                for (i in 0 until sentences.length()) {
                    val sentence = sentences.getJSONArray(i)
                    sb.append(sentence.getString(0))
                }
                val translated = sb.toString().trim()
                if (translated.isNotEmpty()) return@withContext translated
            }
        } catch (e: Exception) {
            android.util.Log.e("AnnouncementTranslator", "Failed to translate to $targetLang: ${e.message}")
        }
        return@withContext text
    }

    /**
     * Translates [originalText] into all supported target languages in parallel.
     * Returns a Map of language code -> translated text.
     */
    suspend fun generateTranslations(originalText: String): Map<String, String> = withContext(Dispatchers.IO) {
        val results = mutableMapOf<String, String>()
        results["original"] = originalText

        val deferreds = TARGET_LANGUAGES.map { lang ->
            async {
                val translated = translateText(originalText, lang)
                lang to translated
            }
        }

        deferreds.awaitAll().forEach { (lang, translated) ->
            results[lang] = translated
        }

        return@withContext results
    }
}
