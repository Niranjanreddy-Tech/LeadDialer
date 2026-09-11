package com.adyapan.leaddialer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adyapan.leaddialer.ui.theme.OutfitFontFamily

class CrashReportActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val exceptionMessage = intent.getStringExtra("exception_message") ?: "Unknown Error"
        val stackTrace = intent.getStringExtra("stack_trace") ?: "No stack trace available."

        // Analyze if it's a device restriction / permission issue or a code bug
        val isDeviceIssue = exceptionMessage.contains("SecurityException", ignoreCase = true) ||
                exceptionMessage.contains("ForegroundService", ignoreCase = true) ||
                exceptionMessage.contains("permission", ignoreCase = true) ||
                exceptionMessage.contains("Background", ignoreCase = true) ||
                exceptionMessage.contains("BadTokenException", ignoreCase = true) ||
                exceptionMessage.contains("SYSTEM_ALERT_WINDOW", ignoreCase = true) ||
                stackTrace.contains("SecurityException", ignoreCase = true) ||
                stackTrace.contains("ForegroundServiceStartNotAllowedException", ignoreCase = true)

        setContent {
            MaterialTheme {
                CrashReportScreen(
                    exceptionMessage = exceptionMessage,
                    stackTrace = stackTrace,
                    isDeviceIssue = isDeviceIssue,
                    onRestart = { restartApp() },
                    onOpenSettings = { openAppSettings() },
                    onCopy = { copyToClipboard(exceptionMessage, stackTrace) }
                )
            }
        }
    }

    private fun restartApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        if (intent != null) {
            startActivity(intent)
        }
        finish()
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivity(intent)
    }

    private fun copyToClipboard(msg: String, trace: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Crash Details", "Message:\n$msg\n\nStacktrace:\n$trace")
        clipboard.setPrimaryClip(clip)
        Toast.makeText(this, "Diagnostics copied to clipboard!", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun CrashReportScreen(
    exceptionMessage: String,
    stackTrace: String,
    isDeviceIssue: Boolean,
    onRestart: () -> Unit,
    onOpenSettings: () -> Unit,
    onCopy: () -> Unit
) {
    val scrollState = rememberScrollState()

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF0F172A) // Sleek slate-dark background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp)
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Icon
            Text(
                text = if (isDeviceIssue) "📱" else "⚙️",
                fontSize = 64.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Main Title
            Text(
                text = "Diagnostic Report",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontFamily = OutfitFontFamily
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Category Label
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isDeviceIssue) Color(0xFF1E3A8A) else Color(0xFF7F1D1D)
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.padding(vertical = 4.dp)
            ) {
                Text(
                    text = if (isDeviceIssue) "PHONE SETTINGS/PERMISSION ISSUE" else "APPLICATION EXCEPTION (BUG)",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    fontFamily = OutfitFontFamily,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Explanation
            Text(
                text = if (isDeviceIssue) {
                    "This issue is caused by your phone's configurations or restricted permissions. Xiaomi, Vivo, and Oppo phones often block background activity or drawing overlays by default. Please grant the requested permissions."
                } else {
                    "This issue is caused by an internal code exception (application bug). Please share the diagnostic trace below with the development team to help fix this error."
                },
                fontSize = 14.sp,
                color = Color(0xFF94A3B8),
                textAlign = TextAlign.Center,
                lineHeight = 20.sp,
                fontFamily = OutfitFontFamily
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Error Message Card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0x15FFFFFF)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Error Message:",
                        fontSize = 11.sp,
                        color = Color(0xFF64748B),
                        fontWeight = FontWeight.Bold,
                        fontFamily = OutfitFontFamily
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = exceptionMessage,
                        fontSize = 13.sp,
                        color = Color(0xFFF1F5F9),
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Stacktrace details card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0x15FFFFFF)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "StackTrace Log:",
                            fontSize = 11.sp,
                            color = Color(0xFF64748B),
                            fontWeight = FontWeight.Bold,
                            fontFamily = OutfitFontFamily
                        )
                        Button(
                            onClick = onCopy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(26.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155))
                        ) {
                            Text("Copy Trace", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stackTrace,
                        fontSize = 11.sp,
                        color = Color(0xFFCBD5E1),
                        fontFamily = FontFamily.Monospace,
                        maxLines = 10
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            // Bottom Buttons
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onRestart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981))
                ) {
                    Text("Restart Application", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }

                if (isDeviceIssue) {
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF38BDF8)),
                        border = ButtonDefaults.outlinedButtonBorder(enabled = true)
                    ) {
                        Text("Open App Permissions", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}
