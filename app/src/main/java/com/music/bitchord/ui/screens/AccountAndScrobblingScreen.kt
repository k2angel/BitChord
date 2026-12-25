package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.music.bitchord.ui.icons.SfIcons
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.subsonic.SubsonicConfig
import com.music.bitchord.subsonic.SubsonicSync
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AccountAndScrobblingScreen(
    signedIn: Boolean,
    account: Account?,
    onSignOut: () -> Unit,
    onOpenDiscord: () -> Unit,
    onOpenServer: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val progress by SubsonicSync.progress.collectAsStateWithLifecycle()
    val discordToken by AppSettings.discordToken.collectAsStateWithLifecycle()
    val discordUsername by AppSettings.discordUsername.collectAsStateWithLifecycle()
    val discordRpcEnabled by AppSettings.discordRpcEnabled.collectAsStateWithLifecycle()
    // Seconds are part of the sync age now, so the row ticks while it is open.
    val now by produceState(System.currentTimeMillis(), progress.lastSuccessAt) {
        if (progress.lastSuccessAt <= 0L) return@produceState
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.account_integrations))

        SettingsGroup(topSpacing = 0.dp) {
            SettingsRow(
                icon = SfIcons.Cloud,
                title = "OpenSubsonic server",
                subtitle = listOfNotNull(
                    SubsonicConfig.baseUrl.takeIf { it.isNotBlank() },
                    SubsonicConfig.username.takeIf { it.isNotBlank() },
                ).joinToString(" · ").ifBlank { "Not configured" },
                onClick = onOpenServer,
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.History,
                title = stringResource(R.string.account_scrobbling),
                subtitle = when {
                    progress.running -> listOfNotNull(progress.stage, progress.detail)
                        .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Syncing…" }
                    progress.error != null -> "Last sync failed: ${progress.error}"
                    progress.lastSuccessAt > 0L -> {
                        val elapsed = (now - progress.lastSuccessAt).coerceAtLeast(0L)
                        when {
                            elapsed < 60_000L -> stringResource(
                                R.string.sync_seconds_ago,
                                (elapsed / 1_000L).toInt(),
                            )
                            elapsed < 3_600_000L -> stringResource(
                                R.string.sync_minutes_ago,
                                (elapsed / 60_000L).toInt(),
                            )
                            else -> {
                                val totalMinutes = elapsed / 60_000L
                                stringResource(
                                    R.string.sync_hours_minutes_ago,
                                    (totalMinutes / 60L).toInt(),
                                    (totalMinutes % 60L).toInt(),
                                )
                            }
                        }
                    }
                    else -> "No library snapshot yet"
                },
                onClick = {
                    if (!progress.running) {
                        SubsonicSync.start(scope) { }
                    }
                },
            )
            if (progress.running) {
                RowDivider()
                TextButton(
                    onClick = { SubsonicSync.cancel() },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) { Text("Cancel sync") }
            }
        }

        SettingsGroup(
            header = stringResource(R.string.rich_presence),
            footer = stringResource(R.string.rich_presence_footer),
        ) {
            SettingsRow(
                icon = ImageVector.vectorResource(R.drawable.ic_discord),
                title = "Discord",
                subtitle = when {
                    discordToken.isEmpty() -> stringResource(R.string.tap_to_connect)
                    !discordRpcEnabled -> stringResource(R.string.connected_presence_off)
                    discordUsername.isNotEmpty() -> stringResource(R.string.sharing_as, discordUsername)
                    else -> stringResource(R.string.sharing_listens)
                },
                onClick = onOpenDiscord,
            )
        }

        if (signedIn) {
            SettingsGroup(topSpacing = 12.dp) {
                DestructiveRow(label = stringResource(R.string.sign_out), onClick = onSignOut)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
