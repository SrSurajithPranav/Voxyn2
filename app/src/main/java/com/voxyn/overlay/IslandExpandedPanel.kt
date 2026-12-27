package com.voxyn.overlay

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxyn.MainActivity
import com.voxyn.pet.PetInteractiveStage
import com.voxyn.pet.PetPreferencesRepository
import com.voxyn.pet.PetSoundManager
import com.voxyn.pet.PetStateBridge
import com.voxyn.pet.PetWardrobeAndSettingsPanel
import com.voxyn.utils.VoxynLogger
import com.voxyn.voice.VoiceInputService
import kotlinx.coroutines.launch

@Composable
internal fun IslandExpandedPanel(
    store: IslandSurfaceStore,
    todoRepository: IslandTodoRepository,
    mediaRepository: IslandMediaRepository,
    activityRepository: IslandActivityRepository,
    petStateBridge: PetStateBridge,
    petPreferencesRepository: PetPreferencesRepository,
    petSoundManager: PetSoundManager,
    requestedTab: Int = 0,
    onCollapse: () -> Unit,
    onTuckForGames: () -> Unit = {},
    onDockToNotch: () -> Unit = {},
    onShortcut: (String) -> Unit
) {
    val state by store.state.collectAsState()
    val petState by petStateBridge.state.collectAsState()
    val todos by todoRepository.items.collectAsState()
    val media by mediaRepository.state.collectAsState()
    val activities by activityRepository.activities.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(requestedTab) }
    LaunchedEffect(requestedTab, state.expanded) {
        if (state.expanded) activeTab = requestedTab
    }
    var todoDraft by remember { mutableStateOf("") }
    var reminderTitle by remember { mutableStateOf("") }
    var reminderMinutes by remember { mutableStateOf("5") }

    val accent = Color(petState.theme.accentArgb)

    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(28.dp),
        color = Color(0xF515171D),
        contentColor = Color.White,
        border = BorderStroke(1.dp, Color(0x2EFFFFFF))
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Live Alert Header + Circular Action Pills (OxygenOS Live Alert style)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = state.label,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${petState.character.displayName} · ${petState.moodLabel}",
                        fontSize = 12.sp,
                        color = Color(0xFF9EA6B2)
                    )
                }

                // Mic / Listening Toggle Circle
                val isPaused = state.voiceState == IslandState.STOPPED
                CircleActionButton(
                    symbol = if (isPaused) "▶" else "🎙",
                    containerColor = if (isPaused) Color(0xFF1F6FEB) else accent.copy(alpha = 0.22f),
                    contentColor = Color.White,
                    onClick = {
                        if (isPaused) {
                            runCatching {
                                context.startForegroundService(
                                    Intent(context, VoiceInputService::class.java).apply {
                                        action = VoiceInputService.ACTION_START_LISTENING
                                        putExtra(VoiceInputService.EXTRA_ACTIVATE_MODE, true)
                                    }
                                )
                            }.onFailure {
                                VoxynLogger.e("Could not resume voice service: ${it.message}", tag = "OVERLAY")
                            }
                        } else {
                            runCatching {
                                context.startService(
                                    Intent(context, VoiceInputService::class.java).apply {
                                        action = VoiceInputService.ACTION_STOP_LISTENING
                                    }
                                )
                            }
                        }
                    }
                )

                // Tuck / Game Stealth Circle
                CircleActionButton(
                    symbol = "⌃",
                    containerColor = Color(0xFF282B33),
                    contentColor = Color(0xFFD0D5DD),
                    onClick = onTuckForGames
                )

                // Close Circle
                CircleActionButton(
                    symbol = "✕",
                    containerColor = Color(0xFF282B33),
                    contentColor = Color.White,
                    onClick = onCollapse
                )
            }

            // Segmented Assistant / Companion Pill Switch
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1F222A), RoundedCornerShape(16.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SegmentedTabButton(
                    label = "Live Control",
                    selected = activeTab == 0,
                    accent = accent,
                    modifier = Modifier.weight(1f),
                    onClick = { activeTab = 0 }
                )
                SegmentedTabButton(
                    label = "Companion",
                    selected = activeTab == 1,
                    accent = accent,
                    modifier = Modifier.weight(1f),
                    onClick = { activeTab = 1 }
                )
            }

            if (activeTab == 1) {
                PetWardrobeAndSettingsPanel(
                    state = petState,
                    preferencesRepository = petPreferencesRepository,
                    soundManager = petSoundManager,
                    visible = state.expanded
                )
            } else {
                PetInteractiveStage(
                    state = petState,
                    soundManager = petSoundManager,
                    visible = state.expanded,
                    onOpenWardrobe = { activeTab = 1 },
                    onCareInteraction = { xp ->
                        scope.launch { petPreferencesRepository.recordCareActivity(xpGain = xp) }
                    }
                )

                var editingTranscript by remember { mutableStateOf(false) }
                var editedTranscript by remember(state.verifiedTranscript, state.partialTranscript) {
                    mutableStateOf(state.verifiedTranscript ?: state.partialTranscript)
                }

                val currentTranscript = when {
                    state.partialTranscript.isNotBlank() -> "Live: ${state.partialTranscript}"
                    state.verifiedTranscript != null -> state.verifiedTranscript.orEmpty()
                    state.transcriptionUnavailable -> "Speech recognition unavailable"
                    state.voiceState == IslandState.RECOVERING -> state.label
                    else -> "Say \"Hey VOXYN\" or tap the mic above"
                }

                if (editingTranscript) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1F222A), RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Correct Transcript", fontSize = 11.sp, color = accent, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = editedTranscript,
                            onValueChange = { editedTranscript = it },
                            singleLine = true,
                            colors = fieldColors(accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val clean = editedTranscript.trim()
                                    if (clean.isNotEmpty()) {
                                        onShortcut(clean)
                                    }
                                    editingTranscript = false
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = accent),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Run", color = Color.Black, fontWeight = FontWeight.Bold) }
                            Button(
                                onClick = { editingTranscript = false },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF333742)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Cancel", color = Color.White) }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1F222A), RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Transcript", fontSize = 11.sp, color = accent, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Edit / Type",
                                fontSize = 11.sp,
                                color = Color(0xFF80DEEA),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable {
                                    editedTranscript = state.verifiedTranscript ?: state.partialTranscript
                                    editingTranscript = true
                                }
                            )
                        }
                        Text(currentTranscript, fontSize = 13.sp, color = Color(0xFFE6EDF3))
                    }
                }

                if (!state.plannerStepText.isNullOrBlank()) {
                    InfoCard("Pilot Execution", state.plannerStepText.orEmpty(), Color(0xFF38BDF8))
                }

                if (state.recentAction != null || state.verificationOutcome != null) {
                    val summary = listOfNotNull(state.recentAction, state.verificationOutcome).joinToString(" · ")
                    InfoCard("Last Action", summary, accent)
                }

                if (!state.lastSourceTitle.isNullOrBlank()) {
                    val freshness = formatFreshness(state.lastRetrievedAtMs)
                    val sourceBody = if (freshness != null) {
                        "${state.lastSourceTitle} · Updated $freshness"
                    } else {
                        state.lastSourceTitle.orEmpty()
                    }
                    val url = state.lastSourceUrl?.takeIf { it.startsWith("http") }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1F222A), RoundedCornerShape(16.dp))
                            .let { m ->
                                if (url != null) {
                                    m.clickable {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }.onFailure { VoxynLogger.w("Could not open source URL: ${it.message}", "OVERLAY") }
                                    }
                                } else m
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("Web Source", fontSize = 11.sp, color = Color(0xFF80CBC4), fontWeight = FontWeight.SemiBold)
                        Text(sourceBody, fontSize = 12.sp, color = Color(0xFFE6EDF3))
                        if (url != null) {
                            Text("Tap to open link", fontSize = 10.sp, color = Color(0xFF64B5F6))
                        }
                    }
                }

                val pipelineBusy = state.voiceState in setOf(
                    IslandState.PROCESSING, IslandState.PLANNING, IslandState.SPEAKING,
                    IslandState.EXECUTING, IslandState.VERIFYING, IslandState.CONFIRMATION
                )
                if (state.voiceState == IslandState.CONFIRMATION || state.pendingApproval != null) {
                    val approval = state.pendingApproval
                    if (approval != null) {
                        var nowMs by remember(approval.id) { mutableStateOf(System.currentTimeMillis()) }
                        LaunchedEffect(approval.id) {
                            while (!approval.isExpired(nowMs)) {
                                kotlinx.coroutines.delay(1_000L)
                                nowMs = System.currentTimeMillis()
                            }
                        }
                        val remainingSec = ((approval.createdAtMs + approval.timeoutMs - nowMs) / 1000L).coerceAtLeast(0L)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0x1FF59E0B), RoundedCornerShape(14.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(approval.title, color = Color(0xFFFCD34D), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                Text("${remainingSec}s", color = Color(0xFFFCD34D), fontSize = 11.sp)
                            }
                            Text(approval.detail, color = Color.White, fontSize = 12.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onShortcut("__APPROVE__") },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                        ) { Text("Confirm", color = Color.Black, fontWeight = FontWeight.Bold) }
                        Button(
                            onClick = { onShortcut("__REJECT__") },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF333742)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                        ) { Text("Reject", color = Color.White) }
                    }
                }

                // Media Session Card
                val track = listOfNotNull(media.title, media.artist).joinToString(" · ")
                val musicStatus = when {
                    !media.accessGranted -> "Enable Notification access to view active media."
                    !media.sessionAvailable -> "No active media playing."
                    track.isBlank() -> if (media.isPlaying) "Media playing" else "Media paused"
                    else -> "$track (${if (media.isPlaying) "Playing" else "Paused"})"
                }
                InfoCard("Now Playing", musicStatus, accent)
                if (!media.accessGranted) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure { VoxynLogger.w("Notification access settings unavailable: ${it.message}", "OVERLAY") }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF262A34)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Allow Media Access", color = Color.White) }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { mediaRepository.skipPrevious() },
                            enabled = media.canSkipPrevious,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF262A34)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Prev", color = Color.White) }
                        Button(
                            onClick = { mediaRepository.togglePlayback() },
                            enabled = media.canTogglePlayback,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F6FEB)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (media.isPlaying) "Pause" else "Play", color = Color.White) }
                        Button(
                            onClick = { mediaRepository.skipNext() },
                            enabled = media.canSkipNext,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF262A34)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Next", color = Color.White) }
                    }
                }

                // Island Behavior & Gaming Stealth Settings
                Text("Dynamic Island Controls", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF9EA6B2))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onDockToNotch,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232630)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Snap to Notch", fontSize = 12.sp, color = Color.White) }
                    Button(
                        onClick = onTuckForGames,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232630)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Tuck for Games", fontSize = 12.sp, color = Color.White) }
                }
                SettingRow("Auto-hide in landscape games", state.autoStealthLandscape) {
                    scope.launch { store.setAutoStealthLandscape(it) }
                }
                SettingRow("Show companion in notch", state.mascotEnabled) {
                    scope.launch { store.setMascotEnabled(it) }
                }
                SettingRow("Minimal pill when idle", state.minimalNotch) {
                    scope.launch { store.setMinimalNotch(it) }
                }

                // Device status
                val battery = state.batteryPercent?.let { "$it%${if (state.charging) " · charging" else ""}" } ?: "Unavailable"
                val headphoneStatus = if (!state.headphoneStatusAvailable) "Unavailable" else if (state.headphonesConnected) "Connected" else "Not connected"
                InfoCard("Device", "Battery: $battery · Audio: $headphoneStatus", accent)

                // Focus Timer & Reminders
                Button(
                    onClick = { scope.launch { activityRepository.schedule(IslandActivityKind.FOCUS_TIMER, "Focus session", 25) } },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232630)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Start 25-min Focus Timer", color = Color.White) }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = reminderTitle,
                        onValueChange = { reminderTitle = it.take(100) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Quick reminder...", color = Color(0xFF7D8590), fontSize = 12.sp) },
                        colors = fieldColors(accent),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = reminderMinutes,
                        onValueChange = { reminderMinutes = it.filter(Char::isDigit).take(4) },
                        modifier = Modifier.weight(0.45f),
                        placeholder = { Text("Min", color = Color(0xFF7D8590), fontSize = 12.sp) },
                        colors = fieldColors(accent),
                        singleLine = true
                    )
                    val parsedMinutes = reminderMinutes.toIntOrNull()
                    Button(
                        onClick = {
                            scope.launch {
                                val scheduled = activityRepository.schedule(IslandActivityKind.REMINDER, reminderTitle, parsedMinutes ?: 0)
                                if (scheduled != null) reminderTitle = ""
                            }
                        },
                        enabled = reminderTitle.trim().isNotEmpty() && parsedMinutes != null && parsedMinutes in 1..10_080,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F6FEB)),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Set", color = Color.White) }
                }

                activities.forEach { activity ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1F222A), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val kindLabel = if (activity.kind == IslandActivityKind.FOCUS_TIMER) "Focus" else "Reminder"
                        val dueText = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(activity.dueAtMillis))
                        Text("$kindLabel · ${activity.title} ($dueText)", Modifier.weight(1f), fontSize = 12.sp, color = Color.White)
                        TextButton(onClick = { scope.launch { activityRepository.cancel(activity.id) } }) {
                            Text("Cancel", color = Color(0xFFFF7B72), fontSize = 12.sp)
                        }
                    }
                }

                // Quick To-Do
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = todoDraft,
                        onValueChange = { todoDraft = it.take(121) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Add to-do...", color = Color(0xFF7D8590), fontSize = 12.sp) },
                        colors = fieldColors(accent),
                        singleLine = true
                    )
                    Button(
                        onClick = { scope.launch { if (todoRepository.add(todoDraft)) todoDraft = "" } },
                        enabled = todoDraft.trim().isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232630)),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Add", color = Color.White) }
                }
                todos.forEach { item ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1F222A), RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = item.completed, onCheckedChange = { checked -> scope.launch { todoRepository.setCompleted(item.id, checked) } })
                        Text(item.title, Modifier.weight(1f), fontSize = 13.sp, color = if (item.completed) Color(0xFF7D8590) else Color.White)
                        TextButton(onClick = { scope.launch { todoRepository.delete(item.id) } }) {
                            Text("Del", color = Color(0xFFFF7B72), fontSize = 12.sp)
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onShortcut("play music") },
                        enabled = !pipelineBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232630)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Play Music", fontSize = 12.sp, color = Color.White) }
                    Button(
                        onClick = {
                            onCollapse()
                            context.startActivity(
                                Intent(context, MainActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F6FEB)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Open VOXYN", fontSize = 12.sp, color = Color.White) }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

@Composable
private fun CircleActionButton(
    symbol: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(containerColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = contentColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SegmentedTabButton(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else Color(0xFF9EA6B2)
        )
    }
}

@Composable
private fun InfoCard(title: String, value: String, accent: Color) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF1F222A), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(title, fontSize = 11.sp, color = accent, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        Text(value, fontSize = 13.sp, color = Color(0xFFE6EDF3))
    }
}

@Composable
private fun SettingRow(title: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF1F222A), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), fontSize = 13.sp, color = Color.White)
        Switch(checked = checked, onCheckedChange = onChanged)
    }
}

@Composable
private fun fieldColors(accent: Color) = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = accent,
    unfocusedBorderColor = Color(0xFF333844),
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    cursorColor = accent
)

private fun formatFreshness(retrievedAtMs: Long?): String? {
    val ts = retrievedAtMs ?: return null
    val elapsedMs = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
    val mins = elapsedMs / 60_000L
    val hours = mins / 60L
    return when {
        mins < 1L -> "just now"
        mins < 60L -> "${mins}m ago"
        hours < 24L -> "${hours}h ago"
        else -> "${hours / 24L}d ago"
    }
}
