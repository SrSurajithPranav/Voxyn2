package com.voxyn.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.voxyn.security.SecureKeyStore
import com.voxyn.ui.theme.VoxynBg
import com.voxyn.ui.theme.VoxynCyan

/**
 * In-app BYOK (Bring Your Own Key) settings dialog backed by [SecureKeyStore].
 * Keys are encrypted with Android Keystore AES-256-GCM; plaintext keys are
 * never logged or displayed after saving.
 */
@Composable
fun ApiKeysDialog(
    savedProviders: Map<String, Boolean>,
    onSaveKey: (providerId: String, apiKey: String) -> Unit,
    onClearKey: (providerId: String) -> Unit,
    onDismiss: () -> Unit
) {
    var groqInput by remember { mutableStateOf("") }
    var openRouterInput by remember { mutableStateOf("") }
    var geminiInput by remember { mutableStateOf("") }
    var claudeInput by remember { mutableStateOf("") }
    var openAiInput by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = VoxynBg,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, VoxynCyan.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Cloud AI Keys (BYOK)",
                    color = VoxynCyan,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Encrypted on-device via Android Keystore. Free-first order: Groq → OpenRouter → Gemini → Claude → OpenAI. Restart app after changing keys.",
                    color = Color(0xFF90A4AE),
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )

                ApiKeyRow(
                    label = "Groq API Key (Free)",
                    placeholder = "gsk_...",
                    isSaved = savedProviders[SecureKeyStore.PROVIDER_GROQ] == true,
                    value = groqInput,
                    onValueChange = { groqInput = it },
                    onSave = {
                        onSaveKey(SecureKeyStore.PROVIDER_GROQ, groqInput)
                        groqInput = ""
                        statusMessage = "Groq key updated."
                    },
                    onClear = {
                        onClearKey(SecureKeyStore.PROVIDER_GROQ)
                        statusMessage = "Groq key removed."
                    }
                )

                ApiKeyRow(
                    label = "OpenRouter API Key (Free)",
                    placeholder = "sk-or-...",
                    isSaved = savedProviders[SecureKeyStore.PROVIDER_OPENROUTER] == true,
                    value = openRouterInput,
                    onValueChange = { openRouterInput = it },
                    onSave = {
                        onSaveKey(SecureKeyStore.PROVIDER_OPENROUTER, openRouterInput)
                        openRouterInput = ""
                        statusMessage = "OpenRouter key updated."
                    },
                    onClear = {
                        onClearKey(SecureKeyStore.PROVIDER_OPENROUTER)
                        statusMessage = "OpenRouter key removed."
                    }
                )

                ApiKeyRow(
                    label = "Gemini API Key (Free)",
                    placeholder = "AIza...",
                    isSaved = savedProviders[SecureKeyStore.PROVIDER_GEMINI] == true,
                    value = geminiInput,
                    onValueChange = { geminiInput = it },
                    onSave = {
                        onSaveKey(SecureKeyStore.PROVIDER_GEMINI, geminiInput)
                        geminiInput = ""
                        statusMessage = "Gemini key updated."
                    },
                    onClear = {
                        onClearKey(SecureKeyStore.PROVIDER_GEMINI)
                        statusMessage = "Gemini key removed."
                    }
                )

                ApiKeyRow(
                    label = "Claude API Key",
                    placeholder = "sk-ant-...",
                    isSaved = savedProviders[SecureKeyStore.PROVIDER_CLAUDE] == true,
                    value = claudeInput,
                    onValueChange = { claudeInput = it },
                    onSave = {
                        onSaveKey(SecureKeyStore.PROVIDER_CLAUDE, claudeInput)
                        claudeInput = ""
                        statusMessage = "Claude key updated."
                    },
                    onClear = {
                        onClearKey(SecureKeyStore.PROVIDER_CLAUDE)
                        statusMessage = "Claude key removed."
                    }
                )

                ApiKeyRow(
                    label = "OpenAI API Key",
                    placeholder = "sk-...",
                    isSaved = savedProviders[SecureKeyStore.PROVIDER_OPENAI] == true,
                    value = openAiInput,
                    onValueChange = { openAiInput = it },
                    onSave = {
                        onSaveKey(SecureKeyStore.PROVIDER_OPENAI, openAiInput)
                        openAiInput = ""
                        statusMessage = "OpenAI key updated."
                    },
                    onClear = {
                        onClearKey(SecureKeyStore.PROVIDER_OPENAI)
                        statusMessage = "OpenAI key removed."
                    }
                )

                statusMessage?.let { msg ->
                    Text(msg, color = Color(0xFF00E676), fontSize = 11.sp)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = VoxynCyan)
                    ) {
                        Text("Close", color = VoxynBg, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ApiKeyRow(
    label: String,
    placeholder: String,
    isSaved: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (isSaved) "Encrypted ✓" else "Not set",
                color = if (isSaved) Color(0xFF00E676) else Color(0xFF546E7A),
                fontSize = 10.sp
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = { Text(placeholder, color = Color(0xFF546E7A), fontSize = 12.sp) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onSave,
                enabled = value.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("Save", color = VoxynCyan, fontSize = 11.sp)
            }
            if (isSaved) {
                TextButton(
                    onClick = onClear,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Text("Clear", color = Color(0xFFFF5252), fontSize = 11.sp)
                }
            }
        }
    }
}
