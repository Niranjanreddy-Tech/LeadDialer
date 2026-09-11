package com.adyapan.leaddialer

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging

/**
 * LanguageNotificationManager — Manages Multi-Lingual FCM Topic Subscriptions.
 * 
 * Subscribes employee devices to language topics (`lang_hi`, `lang_te`, `lang_en`)
 * so Admin can send custom notifications whenever they want via Firebase Console or Admin Panel.
 * No automatic background alarms are scheduled.
 */
object LanguageNotificationManager {

    private const val TAG = "LangNotifManager"

    fun initializeUserLanguageAndTopics(context: Context) {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val uid = user.uid

        FirebaseFirestore.getInstance().collection("users").document(uid).get()
            .addOnSuccessListener { doc ->
                val name = doc.getString("name")?.takeIf { it.isNotBlank() }
                    ?: user.displayName?.takeIf { it.isNotBlank() }
                    ?: user.email?.substringBefore("@")
                    ?: "Team"
                
                val lang = doc.getString("preferredLanguage")
                    ?: doc.getString("language")
                    ?: "en"

                // Save to local cache
                context.getSharedPreferences("app_lang_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("employee_name", name)
                    .putString("preferred_lang", lang)
                    .apply()

                // FCM Topic Subscriptions
                updateFcmTopics(lang)
            }
            .addOnFailureListener {
                val prefs = context.getSharedPreferences("app_lang_prefs", Context.MODE_PRIVATE)
                val lang = prefs.getString("preferred_lang", "en") ?: "en"
                updateFcmTopics(lang)
            }
    }

    fun updateFcmTopics(selectedLang: String) {
        val topics = listOf("lang_hi", "lang_te", "lang_en")
        val activeTopic = "lang_${selectedLang.lowercase()}"

        topics.forEach { topic ->
            if (topic == activeTopic) {
                FirebaseMessaging.getInstance().subscribeToTopic(topic)
                    .addOnCompleteListener { Log.d(TAG, "Subscribed to FCM topic: $topic") }
            } else {
                FirebaseMessaging.getInstance().unsubscribeFromTopic(topic)
            }
        }
    }
}
