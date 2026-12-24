package com.voxyn.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.core.content.ContextCompat
import com.voxyn.overlay.IslandMediaSessionService
import com.voxyn.perception.VoxynAccessibilityService
import com.voxyn.ui.theme.VoxynBg
import com.voxyn.ui.theme.VoxynCyan

data class OnboardingItem(
    val id: String,
    val title: String,
    val description: String,
    val required: Boolean,
    val granted: Boolean
)

data class OnboardingSummary(
    val items: List<OnboardingItem>
) {
    val completedCount: Int get() = items.count { it.granted }
    val totalCount: Int get() = items.size
    val requiredComplete: Boolean get() = items.filter { it.required }.all { it.granted }
    val progressFraction: Float
        get() = if (totalCount == 0) 1f else completedCount.toFloat() / totalCount.toFloat()
}

object OnboardingChecklist {

    fun inspect(
        context: Context,
        localModelPresent: Boolean,
        parakeetModelPresent: Boolean
    ): OnboardingSummary {
        val micGranted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val overlayGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else true

        val a11yEnabled = isAccessibilityEnabled(context)
        val notifListenerEnabled = isNotificationListenerEnabled(context)
        val batteryUnrestricted = isIgnoringBatteryOptimizations(context)

        return OnboardingSummary(
            listOf(
                OnboardingItem(
                    id = "mic",
                    title = "Microphone Access",
                    description = "Required for hands-free voice commands and continuous listening.",
                    required = true,
                    granted = micGranted
                ),
                OnboardingItem(
                    id = "overlay",
                    title = "Dynamic Island Overlay",
                    description = "Allows VOXYN's adaptive HUD and Voxi companion to appear above apps.",
                    required = true,
                    granted = overlayGranted
                ),
                OnboardingItem(
                    id = "accessibility",
                    title = "Accessibility Service",
                    description = "Optional: enables screen reading, scrolling, back/home, and tap actions.",
                    required = false,
                    granted = a11yEnabled
                ),
                OnboardingItem(
                    id = "media_listener",
                    title = "Media Notification Access",
                    description = "Optional: displays live now-playing media controls in Dynamic Island.",
                    required = false,
                    granted = notifListenerEnabled
                ),
                OnboardingItem(
                    id = "battery",
                    title = "Unrestricted Battery",
                    description = "Recommended so Android doesn't kill the voice service in the background.",
                    required = false,
                    granted = batteryUnrestricted
                ),
                OnboardingItem(
                    id = "offline_models",
                    title = "Offline AI Models",
                    description = "Parakeet STT and Gemma/LLaMA local model for 100% offline execution.",
                    required = false,
                    granted = localModelPresent || parakeetModelPresent
                )
            )
        )
    }

    fun openSettingFor(context: Context, itemId: String) {
        val intent = when (itemId) {
            "overlay" -> Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "media_listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "battery" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            } else {
                Intent(Settings.ACTION_SETTINGS)
            }
            else -> Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        runCatching { context.startActivity(intent) }
    }

    private fun isAccessibilityEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val target = ComponentName(context, VoxynAccessibilityService::class.java).flattenToString()
        return enabled.contains(target, ignoreCase = true)
    }

    private fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val target = ComponentName(context, IslandMediaSessionService::class.java).flattenToString()
        return enabled.contains(target, ignoreCase = true)
    }

    private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }
}

@Composable
fun OnboardingChecklistDialog(
    localModelPresent: Boolean,
    parakeetModelPresent: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var summary by remember {
        mutableStateOf(OnboardingChecklist.inspect(context, localModelPresent, parakeetModelPresent))
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = VoxynBg,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, VoxynCyan.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Setup Checklist",
                        color = VoxynCyan,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${summary.completedCount}/${summary.totalCount}",
                        color = if (summary.requiredComplete) Color(0xFF00E676) else Color(0xFFFFAB00),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                LinearProgressIndicator(
                    progress = { summary.progressFraction },
                    color = VoxynCyan,
                    trackColor = VoxynCyan.copy(alpha = 0.15f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )

                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(summary.items, key = { it.id }) { item ->
                        Surface(
                            color = Color(0xFF101926),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (item.granted) Color(0xFF00E676).copy(alpha = 0.4f)
                                else Color(0xFF546E7A).copy(alpha = 0.35f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = if (item.granted) "✓" else if (item.required) "!" else "○",
                                    color = if (item.granted) Color(0xFF00E676)
                                    else if (item.required) Color(0xFFFFAB00)
                                    else Color(0xFF90A4AE),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = item.description,
                                        color = Color(0xFF90A4AE),
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                                if (!item.granted && item.id != "offline_models") {
                                    TextButton(
                                        onClick = { OnboardingChecklist.openSettingFor(context, item.id) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text("Open", color = VoxynCyan, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(
                        onClick = {
                            summary = OnboardingChecklist.inspect(
                                context,
                                localModelPresent,
                                parakeetModelPresent
                            )
                        }
                    ) {
                        Text("Refresh", color = VoxynCyan)
                    }
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = VoxynCyan)
                    ) {
                        Text("Done", color = VoxynBg, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
