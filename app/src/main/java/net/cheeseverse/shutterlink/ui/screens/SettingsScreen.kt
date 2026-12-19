package net.cheeseverse.shutterlink.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.cheeseverse.shutterlink.BuildConfig
import net.cheeseverse.shutterlink.ShutterlinkApplication
import net.cheeseverse.shutterlink.ui.viewmodels.SettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext as ShutterlinkApplication
    val ui by vm.ui.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val stagedBytes = remember(counts) { app.container.staging.totalStagedBytes() }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Settings", style = MaterialTheme.typography.titleLarge) })
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Immich", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Optional. New camera media is downloaded into private staging while you are on camera Wi-Fi, then uploaded to your Immich timeline when the phone is on Wi-Fi with internet. Use an Immich v3 API key with the asset.upload and user.read permissions.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = ui.urlInput,
                            onValueChange = vm::onUrlChange,
                            label = { Text("Immich server URL") },
                            placeholder = { Text("https://immich.example.com") },
                            supportingText = { Text("LAN HTTP is allowed for private/localhost addresses. Public servers must use HTTPS. /api is optional.") },
                            singleLine = true,
                            enabled = !ui.testing,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = ui.apiKeyInput,
                            onValueChange = vm::onApiKeyChange,
                            label = { Text("API key") },
                            placeholder = {
                                Text(if (settings.immichConfigured) "API key saved — leave blank to keep it" else "Paste your Immich API key")
                            },
                            supportingText = { Text("Encrypted with Android Keystore. Backups are disabled for Shutterlink.") },
                            singleLine = true,
                            enabled = !ui.testing,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ui.testMessage?.let { message ->
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        ui.testError?.let { message ->
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                onClick = { vm.testConnectionAndSave() },
                                enabled = !ui.testing && ui.urlInput.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (ui.testing) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Testing…")
                                } else {
                                    Text(if (settings.immichConfigured) "Test & save changes" else "Test & save connection")
                                }
                            }
                            if (settings.immichConfigured) {
                                OutlinedButton(onClick = { vm.clearImmichConfig() }, enabled = !ui.testing) { Text("Remove") }
                            }
                        }
                        if (settings.immichConfigured) {
                            Text(
                                "Saved server: ${settings.immichBaseUrl}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            ui.infoMessage?.let { info ->
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(20.dp))
                            Text(info, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.weight(1f))
                            TextButton(onClick = { vm.dismissInfo() }) { Text("Dismiss") }
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Upload behavior", style = MaterialTheme.typography.titleLarge)
                        ToggleRow(
                            title = "Auto-upload downloads and live transfers",
                            subtitle = "When Immich is configured, media you download manually or receive through Live transfer is queued automatically.",
                            checked = settings.autoUpload,
                            onCheckedChange = vm::setAutoUpload,
                        )
                        ToggleRow(
                            title = "Keep imported originals in the gallery",
                            subtitle = "Off: “Import new” keeps the original only in private staging until Immich accepts it, then deletes it.",
                            checked = settings.keepImportCopies,
                            onCheckedChange = vm::setKeepImportCopies,
                        )
                        ToggleRow(
                            title = "Upload only on Wi-Fi with internet",
                            subtitle = "Recommended for the GX85 workflow. The camera hotspot never counts as an upload network; uploads wait for validated Wi-Fi.",
                            checked = settings.uploadWifiOnly,
                            onCheckedChange = vm::setUploadWifiOnly,
                        )
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Library & upload queue", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Waiting: ${counts.waiting} · In Immich: ${counts.uploaded} · Needs attention: ${counts.authRequired} · Failed: ${counts.failed} · Interrupted: ${counts.interrupted}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "Private staging currently uses ${formatBytes(stagedBytes)}. Pending imports survive app restarts and are deleted after Immich accepts them or reports a duplicate.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FilledTonalButton(onClick = { vm.retryUploads() }, enabled = settings.immichConfigured) {
                            Text("Retry pending uploads")
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("About", style = MaterialTheme.typography.titleLarge)
                        Text("Shutterlink ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "A local-first Wi-Fi transfer app built for the LUMIX GX85 / GX80. It also supports other Image App LUMIX bodies using the same cam.cgi + DLNA protocol. Not affiliated with Panasonic.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Protocol references: laurentmmeyer/lumix-gx80, abichinger/pylumix, SahajJain01/lumix-local, sapoepsilon/lumix-remote, libgphoto2 issue #409. Immich integration targets the v3 REST API.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Camera media is read from the camera’s card; files are validated before they are saved. Immich API keys are stored with Android Keystore and app backups are disabled.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.0f KB".format(kb)
    val mb = kb / 1024.0
    return if (mb < 1024) "%.1f MB".format(mb) else "%.2f GB".format(mb / 1024.0)
}
