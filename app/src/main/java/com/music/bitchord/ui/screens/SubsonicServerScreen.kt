package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.subsonic.SubsonicApi
import com.music.bitchord.subsonic.SubsonicAuthMode
import com.music.bitchord.subsonic.SubsonicConfig
import com.music.bitchord.subsonic.SubsonicSync
import kotlinx.coroutines.launch

/** Edit the single OpenSubsonic server. Library sync lives separately under Account & sync. */
@Composable
fun SubsonicServerScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val progress by SubsonicSync.progress.collectAsStateWithLifecycle()

    var server by rememberSaveable { mutableStateOf(SubsonicConfig.baseUrl) }
    var fallback by rememberSaveable { mutableStateOf(SubsonicConfig.fallbackBaseUrl) }
    var username by rememberSaveable { mutableStateOf(SubsonicConfig.username) }
    var mode by rememberSaveable { mutableStateOf(SubsonicConfig.mode) }
    var secret by rememberSaveable { mutableStateOf(SubsonicConfig.secret) }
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

    fun saveAnd(onSaved: suspend () -> Unit) {
        if (busy || progress.running) return
        if (!validate()) return
        val previous = PreviousServerConfig(
            server = SubsonicConfig.baseUrl,
            fallback = SubsonicConfig.fallbackBaseUrl,
            username = SubsonicConfig.username,
            mode = SubsonicConfig.mode,
            secret = SubsonicConfig.secret,
        )
        SubsonicConfig.save(
            server,
            username,
            mode,
            secret,
            fallbackServerUrl = SubsonicConfig.normalizeServerUrl(fallback),
        )
        busy = true
        message = null
        scope.launch {
            val result = runCatching { SubsonicApi.ping() }
            if (result.isFailure) {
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
                busy = false
                error = result.exceptionOrNull()?.message ?: "Connection failed."
                return@launch
            }
            busy = false
            message = "Connected."
            onSaved()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 20.dp),
    ) {
        SettingsPageTitle(stringResource(R.string.subsonic_server_settings))
        Text(
            "OpenSubsonic server",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        OutlinedTextField(
            value = server,
            onValueChange = { server = it },
            label = { Text("Server URL") },
            singleLine = true,
            enabled = !busy && !progress.running,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = fallback,
            onValueChange = { fallback = it },
            label = { Text("Fallback server URL (optional)") },
            placeholder = { Text("e.g. Tailscale address") },
            singleLine = true,
            enabled = !busy && !progress.running,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text(if (mode == SubsonicAuthMode.API_KEY) "Username (optional)" else "Username") },
            singleLine = true,
            enabled = !busy && !progress.running,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ModeChoice("API key", mode == SubsonicAuthMode.API_KEY, !busy && !progress.running, Modifier.weight(1f)) {
                mode = SubsonicAuthMode.API_KEY
            }
            ModeChoice("Password", mode == SubsonicAuthMode.PASSWORD, !busy && !progress.running, Modifier.weight(1f)) {
                mode = SubsonicAuthMode.PASSWORD
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = secret,
            onValueChange = { secret = it },
            label = { Text(if (mode == SubsonicAuthMode.API_KEY) "API key" else "Password") },
            singleLine = true,
            enabled = !busy && !progress.running,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(18.dp))
        Button(
            onClick = { saveAnd { } },
            enabled = !busy && !progress.running,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(if (busy) "Saving…" else "Save", fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = { saveAnd { message = "Connection successful." } },
            enabled = !busy && !progress.running,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Testing…" else "Test connection") }

        message?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }
        error?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(24.dp))
    }
}

private data class PreviousServerConfig(
    val server: String,
    val fallback: String,
    val username: String,
    val mode: SubsonicAuthMode,
    val secret: String,
)

@Composable
private fun ModeChoice(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        shape = RoundedCornerShape(24.dp),
        modifier = modifier.height(48.dp),
    ) { Text(label, fontWeight = FontWeight.SemiBold) }
}
