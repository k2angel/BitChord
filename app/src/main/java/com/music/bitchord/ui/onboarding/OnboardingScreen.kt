package com.music.bitchord.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.subsonic.SubsonicApi
import com.music.bitchord.subsonic.SubsonicAuthMode
import com.music.bitchord.subsonic.SubsonicConfig
import com.music.bitchord.subsonic.SubsonicSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * First-run setup for the single OpenSubsonic server.
 *
 * The listener enters the server address and credentials, optionally tests the
 * connection, then runs the manual full-library sync. Onboarding only finishes
 * after a sync commits its snapshot, so the tabs never open onto an empty
 * database that failed halfway through.
 */
@Composable
fun OnboardingScreen(
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val progress by SubsonicSync.progress.collectAsState()

    var server by rememberSaveable { mutableStateOf(SubsonicConfig.baseUrl) }
    var fallback by rememberSaveable { mutableStateOf(SubsonicConfig.fallbackBaseUrl) }
    var username by rememberSaveable { mutableStateOf(SubsonicConfig.username) }
    var mode by rememberSaveable { mutableStateOf(SubsonicConfig.mode) }
    var secret by rememberSaveable { mutableStateOf(if (SubsonicConfig.isConfigured) SubsonicConfig.secret else "") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun validate(): Boolean {
        val url = SubsonicConfig.normalizeServerUrl(server)
        if (url.isBlank()) {
            error = "Enter the OpenSubsonic server address."
            return false
        }
        if (secret.isBlank()) {
            error = if (mode == SubsonicAuthMode.API_KEY) "Enter an API key." else "Enter the password."
            return false
        }
        if (mode == SubsonicAuthMode.PASSWORD && username.isBlank()) {
            error = "Enter the username."
            return false
        }
        error = null
        server = url
        return true
    }

    fun pingThen(startSync: Boolean) {
        if (busy || progress.running) return
        if (!validate()) return
        val previous = PreviousConfig(
            SubsonicConfig.baseUrl,
            SubsonicConfig.fallbackBaseUrl,
            SubsonicConfig.username,
            SubsonicConfig.mode,
            SubsonicConfig.secret,
        )
        SubsonicConfig.save(
            SubsonicConfig.normalizeServerUrl(server),
            username,
            mode,
            secret,
            fallbackServerUrl = SubsonicConfig.normalizeServerUrl(fallback),
        )
        server = SubsonicConfig.baseUrl
        focusManager.clearFocus()
        busy = true
        message = null
        scope.launch {
            val result = runCatching { SubsonicApi.ping() }
            busy = false
            result.fold(
                onSuccess = {
                    if (startSync) {
                        message = "Connected. Syncing library…"
                        SubsonicSync.start(scope) { ok ->
                            scope.launch(Dispatchers.Main) {
                                if (ok) {
                                    onFinish()
                                } else {
                                    error = SubsonicSync.progress.value.error
                                        ?: "Sync was cancelled. The previous snapshot was kept."
                                }
                            }
                        }
                    } else {
                        message = "Connection successful."
                    }
                },
                onFailure = {
                    if (previous.server.isNotBlank() && previous.secret.isNotBlank()) {
                        SubsonicConfig.save(
                            previous.server,
                            previous.username,
                            previous.mode,
                            previous.secret,
                            fallbackServerUrl = previous.fallback,
                        )
                    } else {
                        SubsonicConfig.clear()
                    }
                    server = SubsonicConfig.baseUrl
                    error = it.message ?: "Connection failed."
                },
            )
        }
    }


    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .widthIn(max = 560.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 28.dp, vertical = 36.dp),
        ) {
            Text(
                text = "Connect your music server",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "BitChord is an OpenSubsonic player. Enter the server address and an API key or password; your library is copied to this device for browsing.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(28.dp))

            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("Server URL") },
                placeholder = { Text("http://192.168.1.10:4533") },
                singleLine = true,
                enabled = !busy && !progress.running,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                colors = onboardingFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = fallback,
                onValueChange = { fallback = it },
                label = { Text("Fallback server URL (optional)") },
                placeholder = { Text("e.g. Tailscale address") },
                singleLine = true,
                enabled = !busy && !progress.running,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                colors = onboardingFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text(if (mode == SubsonicAuthMode.API_KEY) "Username (optional)" else "Username") },
                singleLine = true,
                enabled = !busy && !progress.running,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                colors = onboardingFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Authentication",
                color = Color.White.copy(alpha = 0.72f),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ModeButton(
                    label = "API key",
                    selected = mode == SubsonicAuthMode.API_KEY,
                    enabled = !busy && !progress.running,
                    onClick = { mode = SubsonicAuthMode.API_KEY },
                    modifier = Modifier.weight(1f),
                )
                ModeButton(
                    label = "Password",
                    selected = mode == SubsonicAuthMode.PASSWORD,
                    enabled = !busy && !progress.running,
                    onClick = { mode = SubsonicAuthMode.PASSWORD },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = secret,
                onValueChange = { secret = it },
                label = { Text(if (mode == SubsonicAuthMode.API_KEY) "API key" else "Password") },
                singleLine = true,
                enabled = !busy && !progress.running,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                colors = onboardingFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(20.dp))
            if (progress.running) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
                        .padding(18.dp),
                ) {
                    Text(
                        text = "Syncing library",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = listOfNotNull(
                            progress.stage.takeIf { it.isNotBlank() },
                            progress.detail.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { "Working…" },
                        color = Color.White.copy(alpha = 0.80f),
                    )
                    if (progress.current > 0) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = progress.current.toString(),
                            color = Color.White.copy(alpha = 0.60f),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                OutlinedButtonRow(
                    label = "Cancel sync",
                    enabled = true,
                    onClick = { SubsonicSync.cancel() },
                )
            } else {
                Button(
                    onClick = { pingThen(startSync = true) },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                        disabledContainerColor = Color.White.copy(alpha = 0.35f),
                    ),
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Text(
                        text = if (busy) "Connecting…" else "Connect and sync library",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButtonRow(
                    label = if (busy) "Testing…" else "Test connection",
                    enabled = !busy,
                    onClick = { pingThen(startSync = false) },
                )
            }

            message?.let {
                Spacer(Modifier.height(14.dp))
                Text(it, color = Color(0xFF9BE7B0), style = MaterialTheme.typography.bodyMedium)
            }
            error?.let {
                Spacer(Modifier.height(14.dp))
                Text(it, color = Color(0xFFFF9AA2), style = MaterialTheme.typography.bodyMedium)
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = "Syncing copies artists, albums, tracks and playlists into a local snapshot. You can re-sync manually later from Settings.",
                color = Color.White.copy(alpha = 0.50f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun onboardingFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    disabledTextColor = Color.White.copy(alpha = 0.5f),
    focusedLabelColor = Color.White,
    unfocusedLabelColor = Color.White.copy(alpha = 0.7f),
    focusedBorderColor = Color.White,
    unfocusedBorderColor = Color.White.copy(alpha = 0.35f),
    focusedPlaceholderColor = Color.White.copy(alpha = 0.35f),
    unfocusedPlaceholderColor = Color.White.copy(alpha = 0.35f),
    cursorColor = Color.White,
)

@Composable
private fun ModeButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color.White else Color.White.copy(alpha = 0.12f),
            contentColor = if (selected) Color.Black else Color.White,
            disabledContainerColor = Color.White.copy(alpha = 0.08f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
        shape = RoundedCornerShape(24.dp),
        modifier = modifier.height(48.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun OutlinedButtonRow(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            containerColor = Color.White.copy(alpha = 0.14f),
            contentColor = Color.White,
            disabledContainerColor = Color.White.copy(alpha = 0.08f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

private data class PreviousConfig(
    val server: String,
    val fallback: String,
    val username: String,
    val mode: SubsonicAuthMode,
    val secret: String,
)
