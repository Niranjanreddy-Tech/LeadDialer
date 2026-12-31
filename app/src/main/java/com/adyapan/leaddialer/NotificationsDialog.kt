package com.adyapan.leaddialer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun NotificationsDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        NotificationsContent(onDismiss = onDismiss)
    }
}

/** Standalone content — used by both Dialog wrapper and BottomSheetDialog (MainActivity). */
@Composable
fun NotificationsContent(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val announcements = remember { mutableStateListOf<Map<String, Any>>() }
    var loading by remember { mutableStateOf(true) }

    // Fetch announcements ONCE when opened, respecting user's language preference
    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("app_lang_prefs", android.content.Context.MODE_PRIVATE)
        val userLang = prefs.getString("preferred_lang", "en") ?: "en"

        try {
            val snap = FirebaseFirestore.getInstance()
                .collection("announcements")
                .orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .limit(30)
                .get()
                .await()

            loading = false
            if (snap != null) {
                val cutoffMs = System.currentTimeMillis() - (24L * 60L * 60L * 1000L)
                announcements.clear()
                for (doc in snap.documents) {
                    val rawTs = doc.get("createdAt") ?: doc.get("timestamp")
                    val createdMs = when (rawTs) {
                        is Number -> rawTs.toLong()
                        is com.google.firebase.Timestamp -> rawTs.toDate().time
                        else -> 0L
                    }
                    // Hide announcements older than 24 hours
                    if (createdMs > 0L && createdMs < cutoffMs) continue

                    @Suppress("UNCHECKED_CAST")
                    val targetLangs  = doc.get("targetLangs") as? List<String>
                    val targetLangOld = doc.getString("targetLang")

                    val shouldShow = when {
                        targetLangs   != null -> targetLangs.contains("all") ||
                                targetLangs.any { it.equals(userLang, ignoreCase = true) }
                        targetLangOld != null -> targetLangOld == "all" ||
                                targetLangOld.equals(userLang, ignoreCase = true)
                        else -> true
                    }
                    if (shouldShow) {
                        @Suppress("UNCHECKED_CAST")
                        val translations = doc.get("translations") as? Map<String, String>
                        val textToShow = translations?.get(userLang) ?: doc.getString("text") ?: ""

                        announcements.add(mapOf(
                            "text"      to textToShow,
                            "createdAt" to createdMs
                        ))
                    }
                }
            }
        } catch (e: Exception) {
            loading = false
            android.util.Log.w("NotificationsContent", "Failed to fetch announcements: ${e.message}")
        }
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.75f)
            .padding(vertical = 16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {

            // ── Header ───────────────────────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("📢", fontSize = 18.sp, modifier = Modifier.padding(end = 8.dp))
                    Text(
                        text = "Announcements",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1E293B)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color(0xFF64748B)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Color(0xFFE2E8F0)
            )

            // ── Body ─────────────────────────────────────────────────────────
            when {
                loading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = Color(0xFFFF6A00))
                    }
                }
                announcements.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("📭", fontSize = 32.sp)
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "No announcements yet",
                                color = Color(0xFF94A3B8),
                                fontSize = 14.sp
                            )
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(announcements) { item ->
                            val text      = item["text"]      as? String ?: ""
                            val createdAt = item["createdAt"] as? Long   ?: 0L
                            val timeStr   = SimpleDateFormat(
                                "dd MMM yyyy • hh:mm a", Locale.getDefault()
                            ).format(Date(createdAt))

                            Card(
                                shape  = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = Color(0xFFFFF7ED)   // warm orange tint
                                ),
                                border = BorderStroke(1.dp, Color(0xFFFF6A00).copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = text,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF1E293B),
                                        lineHeight = 18.sp
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = timeStr,
                                        fontSize = 10.sp,
                                        color = Color(0xFF94A3B8)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
