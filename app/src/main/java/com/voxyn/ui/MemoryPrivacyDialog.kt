package com.voxyn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voxyn.memory.LearnedCommand

@Composable
fun MemoryPrivacyDialog(
    notes: List<String>,
    autoMemoryEnabled: Boolean,
    learnedCommands: List<LearnedCommand>,
    onToggleAutoMemory: (Boolean) -> Unit,
    onDeleteNote: (Int) -> Unit,
    onClearNotes: () -> Unit,
    onForgetCommand: (String) -> Unit,
    onClearCommands: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF0E1621),
        title = {
            Text(
                "Memory & Privacy",
                color = Color(0xFF00E5FF),
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF161F2B), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            "Auto-extract personal facts",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            "Captures non-secret details like your name or preferences on-device",
                            color = Color(0xFF90A4AE),
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = autoMemoryEnabled,
                        onCheckedChange = onToggleAutoMemory,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = Color(0xFF00E5FF)
                        )
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Saved Notes (${notes.size})",
                        color = Color(0xFFE2E8F0),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (notes.isNotEmpty()) {
                        TextButton(onClick = onClearNotes) {
                            Text("Wipe All", color = Color(0xFFFF5252), fontSize = 11.sp)
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp, max = 140.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (notes.isEmpty()) {
                        item {
                            Text(
                                "No saved personal notes yet.",
                                color = Color(0xFF64748B),
                                fontSize = 11.sp
                            )
                        }
                    } else {
                        itemsIndexed(notes) { index, note ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF161F2B), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    note,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f).padding(end = 6.dp)
                                )
                                TextButton(onClick = { onDeleteNote(index) }) {
                                    Text("Delete", color = Color(0xFFFF8A80), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Learned Voice Shortcuts (${learnedCommands.size})",
                        color = Color(0xFFE2E8F0),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (learnedCommands.isNotEmpty()) {
                        TextButton(onClick = onClearCommands) {
                            Text("Reset", color = Color(0xFFFFAB00), fontSize = 11.sp)
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp, max = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (learnedCommands.isEmpty()) {
                        item {
                            Text(
                                "No learned command shortcuts yet.",
                                color = Color(0xFF64748B),
                                fontSize = 11.sp
                            )
                        }
                    } else {
                        itemsIndexed(learnedCommands) { _, cmd ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF161F2B), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(cmd.normalizedPhrase, color = Color.White, fontSize = 11.sp)
                                    Text(
                                        "${cmd.action} • ${cmd.hitCount} uses",
                                        color = Color(0xFF81D4FA),
                                        fontSize = 10.sp
                                    )
                                }
                                OutlinedButton(
                                    onClick = { onForgetCommand(cmd.normalizedPhrase) },
                                    border = BorderStroke(1.dp, Color(0x44FF5252)),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text("Forget", color = Color(0xFFFF8A80), fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF))
            ) {
                Text("Done", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    )
}
