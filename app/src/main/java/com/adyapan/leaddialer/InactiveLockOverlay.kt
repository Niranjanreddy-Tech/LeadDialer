package com.adyapan.leaddialer

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adyapan.leaddialer.ui.theme.OutfitFontFamily
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen lock overlay shown when an employee sets workStatus = "inactive".
 * Blocks all app navigation — only "Mark as Active" button is functional.
 *
 * This is rendered as a ComposeView added on top of MainActivity's window via addContentView().
 */
@Composable
fun InactiveLockOverlay(
    employeeName: String,
    reason: String,
    inactiveSinceMs: Long
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(false) }

    // Pulsing animation for the red dot
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    // Duration of inactivity
    val durationText = remember(inactiveSinceMs) {
        if (inactiveSinceMs <= 0L) ""
        else {
            val sdf = SimpleDateFormat("hh:mm a", Locale.getDefault())
            "Since ${sdf.format(Date(inactiveSinceMs))}"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF0B0F19), Color(0xFF1A0A1A))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {

            // ── Pulsing Red Circle ─────────────────────────────────────────
            Box(
                modifier = Modifier
                    .size(110.dp)
                    .scale(pulseScale)
                    .clip(CircleShape)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xFFDC2626), Color(0xFF7F1D1D))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text("🔒", fontSize = 44.sp)
            }

            Spacer(Modifier.height(28.dp))

            // ── Title ──────────────────────────────────────────────────────
            Text(
                text = "You Are Inactive",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontFamily = OutfitFontFamily,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(6.dp))

            if (durationText.isNotBlank()) {
                Text(
                    text = durationText,
                    fontSize = 13.sp,
                    color = Color(0xFFEF4444),
                    fontFamily = OutfitFontFamily
                )
                Spacer(Modifier.height(12.dp))
            }

            // ── Reason Card ────────────────────────────────────────────────
            if (reason.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0x1AFFFFFF))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Reason",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8),
                            fontFamily = OutfitFontFamily,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = reason,
                            fontSize = 15.sp,
                            color = Color.White,
                            fontFamily = OutfitFontFamily
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // ── Info Text ──────────────────────────────────────────────────
            Text(
                text = "App access is locked while you are inactive.\nTap below to resume work.",
                fontSize = 13.sp,
                color = Color(0xFF64748B),
                textAlign = TextAlign.Center,
                fontFamily = OutfitFontFamily,
                lineHeight = 20.sp
            )

            Spacer(Modifier.height(32.dp))

            // ── Mark as Active Button ──────────────────────────────────────
            Button(
                onClick = {
                    if (!isLoading) {
                        isLoading = true
                        scope.launch {
                            FirestoreSource.updateWorkStatus(
                                status          = "active",
                                reason          = "",
                                name            = employeeName,
                                context         = context,
                                inactiveSinceMs = inactiveSinceMs
                            )
                            // Overlay will auto-hide via MainActivity's Firestore listener
                            isLoading = false
                        }
                    }
                },
                enabled = !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF16A34A),
                    disabledContainerColor = Color(0xFF166534)
                )
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp
                    )
                } else {
                    Text(
                        "🟢  Mark as Active",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        fontFamily = OutfitFontFamily
                    )
                }
            }
        }
    }
}
