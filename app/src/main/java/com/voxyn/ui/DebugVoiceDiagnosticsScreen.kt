package com.voxyn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.voxyn.BuildConfig
import com.voxyn.ui.theme.VoxynBg
import com.voxyn.ui.theme.VoxynCyan
import com.voxyn.ui.theme.VoxynSurface
import com.voxyn.voice.UtteranceDiagnosticRecord
import com.voxyn.voice.VoiceDiagnosticSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DIAG_ACCEPT = Color(0xFF00E676)
private val DIAG_REJECT = Color(0xFFFF5252)
private val DIAG_WARN = Color(0xFFFFAB00)
private val DIAG_MUTED = Color(0xFF90A4AE)

/**
 * Debug-only full-screen Voice Diagnostics modal showing live per-utterance
 * telemetry and explicit opt-in switches for debug external log sinks.
 */
@Composable
fun DebugVoiceDiagnosticsDialog(
    utterances: List<UtteranceDiagnosticRecord>,
    snapshot: VoiceDiagnosticSnapshot,
    sanitizedReport: String,
    fileLogOptIn: Boolean,
    httpLogOptIn: Boolean,
    onToggleFileLog: (Boolean) -> Unit,
    onToggleHttpLog: (Boolean) -> Unit,
    onClearHistory: () -> Unit,
    onRefreshReport: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!BuildConfig.DEBUG) return

    var selectedTab by remember { mutableStateOf(0) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            shape = RoundedCornerShape(18.dp),
            color = VoxynBg,
            border = BorderStroke(1.dp, Color(0x33FFFFFF))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Voice Diagnostics (Debug Only)",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Engine: ${snapshot.activeEngine} · Route: ${snapshot.audioRoute} · ${utterances.size} utterances",
                            color = DIAG_MUTED,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    TextButton(onClick = onClearHistory) {
                        Text("Clear", color = DIAG_WARN, fontSize = 12.sp)
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = VoxynCyan, fontSize = 12.sp)
                    }
                }

                // Debug-only external log sink opt-ins
                Surface(
                    color = VoxynSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0x28FFFFFF))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "DEBUG LOG SINKS (OPT-IN · DISABLED IN RELEASE)",
                            color = VoxynCyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Save voxyn_status.log in Downloads", color = Color.White, fontSize = 12.sp)
                                Text("Off by default; writes full debug logs to MediaStore Downloads", color = DIAG_MUTED, fontSize = 10.sp)
                            }
                            Switch(checked = fileLogOptIn, onCheckedChange = onToggleFileLog)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Stream logs to 127.0.0.1:19090", color = Color.White, fontSize = 12.sp)
                                Text("Off by default; for local adb/Termux debugging only", color = DIAG_MUTED, fontSize = 10.sp)
                            }
                            Switch(checked = httpLogOptIn, onCheckedChange = onToggleHttpLog)
                        }
                    }
                }

                // Sub-tabs
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { selectedTab = 0 },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedTab == 0) VoxynCyan else VoxynSurface
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        Text(
                            "Utterances (${utterances.size})",
                            color = if (selectedTab == 0) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Button(
                        onClick = {
                            onRefreshReport()
                            selectedTab = 1
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedTab == 1) VoxynCyan else VoxynSurface
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        Text(
                            "Sanitized Report & SDK",
                            color = if (selectedTab == 1) Color.Black else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                if (selectedTab == 0) {
                    if (utterances.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .background(VoxynSurface, RoundedCornerShape(12.dp))
                                .border(1.dp, Color(0x1EFFFFFF), RoundedCornerShape(12.dp))
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No utterances recorded yet.\nSay \"Hey VOXYN\" or speak a command to inspect wake result, transcript, speaker score, threshold, audio route, VAD length, and rejection reason per utterance.",
                                color = DIAG_MUTED,
                                fontSize = 12.sp,
                                lineHeight = 18.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(utterances, key = { it.id }) { item ->
                                UtteranceDiagnosticCard(item)
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(VoxynSurface, RoundedCornerShape(12.dp))
                            .border(1.dp, Color(0x1EFFFFFF), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRefreshReport,
                            border = BorderStroke(1.dp, VoxynCyan),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Refresh & Save 1h Temp Snapshot", color = VoxynCyan, fontSize = 11.sp)
                        }
                        Text(
                            text = sanitizedReport,
                            color = Color(0xFFCFD8DC),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UtteranceDiagnosticCard(record: UtteranceDiagnosticRecord) {
    val accent = if (record.accepted) DIAG_ACCEPT else DIAG_REJECT
    val timeText = remember(record.timestampMs) {
        runCatching {
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(record.timestampMs))
        }.getOrDefault(record.timestampMs.toString())
    }
    val scoreText = record.speakerScore?.let { String.format(Locale.US, "%.3f", it) } ?: "N/A"
    val thresholdText = record.speakerThreshold?.let { String.format(Locale.US, "%.3f", it) } ?: "N/A"
    val vadLengthText = record.vadAudioDurationMs?.let {
        "$it ms (raw capture ${record.capturedAudioDurationMs} ms)"
    } ?: "N/A — no Silero VAD (raw capture ${record.capturedAudioDurationMs} ms)"

    Surface(
        color = VoxynSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$timeText · ${record.listeningMode} · ${record.engineName}",
                    color = DIAG_MUTED,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (record.accepted) "ACCEPTED" else "REJECTED",
                    color = accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            DiagField("Wake Result", record.wakeResult, accent)
            DiagField("Transcript", record.transcript.ifBlank { "<none>" }, Color.White)
            DiagField("Speaker Score / Threshold", "$scoreText / $thresholdText (${record.speakerOutcome})", Color(0xFF80DEEA))
            DiagField("Audio Route", record.audioRoute, Color(0xFFE0E0E0))
            DiagField("Audio Length after VAD", vadLengthText, Color(0xFFE0E0E0))
            DiagField(
                "Rejection Reason",
                record.rejectionReason.ifBlank { "None" },
                if (record.rejectionReason.isNotBlank()) DIAG_WARN else DIAG_MUTED
            )

            Spacer(Modifier.height(2.dp))
            Text(
                text = "RMS: ${String.format(Locale.US, "%.1f", record.rmsEnergyDb)} dBFS · Clipping: ${record.isClipping} · Inference: ${record.asrLatencyMs} ms",
                color = DIAG_MUTED,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun DiagField(label: String, value: String, valueColor: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "$label:",
            color = DIAG_MUTED,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.58f)
        )
    }
}
