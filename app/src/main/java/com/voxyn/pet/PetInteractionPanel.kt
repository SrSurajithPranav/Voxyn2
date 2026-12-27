package com.voxyn.pet

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Interactive companion stage shown in the expanded Dynamic Island.
 * Supports tap, double-tap, optional Pet Room backdrop, and personality speech bubbles.
 */
@Composable
fun PetInteractiveStage(
    state: PetPresentationState,
    soundManager: PetSoundManager,
    visible: Boolean = true,
    onOpenWardrobe: (() -> Unit)? = null,
    onCareInteraction: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val controller = rememberPetAnimationController(state, visible = visible)
    val effectiveExpression = controller.activeExpressionOverride ?: state.expression
    val bubble = controller.activeBubbleOverride ?: state.bubbleText
    val moodLabel = PetDialogueProvider.moodLabelFor(effectiveExpression)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (state.roomEnabled) 156.dp else 118.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF101924))
            .border(1.dp, Color(state.theme.accentArgb).copy(alpha = 0.28f), RoundedCornerShape(18.dp))
    ) {
        if (state.roomEnabled) {
            PetRoomScene(
                state = state,
                motion = controller.motion,
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PetComposeCanvas(
                state = state,
                motion = controller.motion,
                expressionOverride = controller.activeExpressionOverride,
                interactive = true,
                onTap = {
                    val expr = controller.onTap(state.character, context)
                    val effect = if (expr == PetExpression.POKE_HAPPY) PetSoundEffect.HAPPY_REACTION else PetSoundEffect.SURPRISE
                    soundManager.play(effect, state)
                    onCareInteraction?.invoke(3)
                },
                onDoubleTap = {
                    controller.onDoubleTap(state.character, context)
                    soundManager.play(PetSoundEffect.HAPPY_REACTION, state)
                    onCareInteraction?.invoke(5)
                },
                onLongPress = { onOpenWardrobe?.invoke() },
                modifier = Modifier
                    .size(96.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            )

            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = state.character.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(state.theme.rimArgb)
                    )
                    Text(
                        text = moodLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(state.theme.accentArgb)
                    )
                }

                Text(
                    text = "Lv ${state.bondLevel} · ${state.bondXp} XP · ${state.streakDays}d streak",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF90CAF9)
                )

                if (!bubble.isNullOrBlank()) {
                    Text(
                        text = "\"$bubble\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        modifier = Modifier
                            .background(Color(0xAA0B1119), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                } else {
                    Text(
                        text = "Tap to say hi · Double-tap to play",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB0C4D4)
                    )
                }

                if (onOpenWardrobe != null) {
                    Text(
                        text = "Customize ${state.character.displayName}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF80DEEA),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button, onClick = onOpenWardrobe)
                            .padding(vertical = 12.dp)
                    )
                }
            }
        }
    }
}

/**
 * Full wardrobe, character selector, room theme selector, and companion preferences view.
 * Supports previewing accessories before saving or resetting to default.
 */
@Composable
fun PetWardrobeAndSettingsPanel(
    state: PetPresentationState,
    preferencesRepository: PetPreferencesRepository,
    soundManager: PetSoundManager,
    visible: Boolean = true,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var previewCharacter by remember(state.character.id) { mutableStateOf(state.character.id) }
    var previewThemeId by remember(state.theme.id) { mutableStateOf<String?>(state.theme.id) }
    var previewAccessories by remember(state.equippedAccessories) { mutableStateOf(state.equippedAccessories) }
    var previewRoomId by remember(state.roomTheme.id) { mutableStateOf(state.roomTheme.id) }

    val previewCharDef = PetCharacters.byId(previewCharacter)
    val previewState = remember(state, previewCharacter, previewThemeId, previewAccessories, previewRoomId) {
        state.copy(
            character = previewCharDef,
            theme = PetThemeCatalog.byId(previewThemeId, previewCharDef.defaultTheme),
            equippedAccessories = previewAccessories,
            roomTheme = PetRoomCatalog.byId(previewRoomId)
        )
    }

    val hasUnsavedChanges = previewCharacter != state.character.id ||
        previewThemeId != state.theme.id ||
        previewAccessories != state.equippedAccessories ||
        previewRoomId != state.roomTheme.id

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PetInteractiveStage(
            state = previewState,
            soundManager = soundManager,
            visible = visible
        )

        if (hasUnsavedChanges) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            preferencesRepository.applyWardrobe(
                                characterId = previewCharacter,
                                colorThemeId = previewThemeId,
                                accessories = previewAccessories,
                                roomThemeId = previewRoomId
                            )
                            soundManager.play(PetSoundEffect.SUCCESS, previewState)
                        }
                    },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Save look")
                }
                OutlinedButton(
                    onClick = {
                        previewCharacter = state.character.id
                        previewThemeId = state.theme.id
                        previewAccessories = state.equippedAccessories
                        previewRoomId = state.roomTheme.id
                    },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Discard")
                }
            }
        }

        // Character selection
        SectionHeader("Companion")
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PetCharacters.all.forEach { charDef ->
                val selected = previewCharacter == charDef.id
                ChipButton(
                    label = charDef.displayName,
                    selected = selected,
                    accent = Color(charDef.defaultTheme.accentArgb),
                    onClick = {
                        previewCharacter = charDef.id
                        previewThemeId = charDef.defaultTheme.id
                        soundManager.play(PetSoundEffect.GENTLE_TAP, previewState)
                    }
                )
            }
        }

        // Color themes
        SectionHeader("Color theme")
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PetThemeCatalog.all.forEach { theme ->
                val selected = previewState.theme.id == theme.id
                ChipButton(
                    label = theme.displayName,
                    selected = selected,
                    accent = Color(theme.accentArgb),
                    onClick = { previewThemeId = theme.id }
                )
            }
        }

        // Accessories by slot
        AccessorySlot.entries.forEach { slot ->
            SectionHeader(slot.label)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val equipped = previewAccessories[slot]
                ChipButton(
                    label = "None",
                    selected = equipped == null,
                    accent = Color(0xFF80DEEA),
                    onClick = {
                        previewAccessories = previewAccessories - slot
                    }
                )
                PetAccessoryCatalog.forSlot(slot).forEach { acc ->
                    ChipButton(
                        label = acc.displayName,
                        selected = equipped == acc,
                        accent = Color(previewState.theme.accentArgb),
                        onClick = {
                            previewAccessories = previewAccessories + (slot to acc)
                        }
                    )
                }
            }
        }

        // Room themes
        SectionHeader("Room theme")
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PetRoomCatalog.all.forEach { room ->
                ChipButton(
                    label = room.displayName,
                    selected = previewRoomId == room.id,
                    accent = Color(room.accentArgb),
                    onClick = { previewRoomId = room.id }
                )
            }
        }

        OutlinedButton(
            onClick = {
                scope.launch {
                    preferencesRepository.resetWardrobeToDefault()
                }
            },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Reset wardrobe to default")
        }

        // Companion settings
        SectionHeader("Companion preferences")
        PetToggleRow("Show Pet Room", state.roomEnabled) {
            scope.launch { preferencesRepository.setRoomEnabled(it) }
        }
        PetToggleRow("Pet animations", state.animationsEnabled) {
            scope.launch { preferencesRepository.setAnimationsEnabled(it) }
        }
        PetToggleRow("Reduce motion", state.reduceMotion) {
            scope.launch { preferencesRepository.setReduceMotionOverride(it) }
        }
        PetToggleRow("Companion sounds", state.soundEnabled) {
            scope.launch { preferencesRepository.setSoundEnabled(it) }
        }
        PetToggleRow("Haptic feedback", state.hapticsEnabled) {
            scope.launch { preferencesRepository.setHapticsEnabled(it) }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = Color(0xFF80DEEA),
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun ChipButton(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else Color(0xFF151E28))
            .border(1.dp, if (selected) accent else Color(0x33FFFFFF), RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun PetToggleRow(
    title: String,
    checked: Boolean,
    onChanged: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .background(Color(0xFF151E28), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .semantics { contentDescription = "$title toggle" },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChanged)
    }
}
