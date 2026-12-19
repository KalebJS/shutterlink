package net.cheeseverse.shutterlink.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.data.model.CameraConnectionState
import net.cheeseverse.shutterlink.data.model.ImportState
import net.cheeseverse.shutterlink.data.model.LiveTransferState
import net.cheeseverse.shutterlink.data.model.cameraDisplayName
import net.cheeseverse.shutterlink.ui.components.StepNumber
import net.cheeseverse.shutterlink.ui.viewmodels.HomeViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val cameraState by vm.cameraState.collectAsStateWithLifecycle()
    val liveState by vm.liveState.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val importState by vm.importState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun showMessage(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    var showManualIp by rememberSaveable { mutableStateOf(false) }
    var manualIp by rememberSaveable { mutableStateOf("") }
    var pendingAfterLocal by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingAfterNotifications by remember { mutableStateOf<(() -> Unit)?>(null) }

    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingAfterLocal
        pendingAfterLocal = null
        if (granted) action?.invoke() else showMessage("Local network access is required to reach your camera on Wi-Fi.")
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val action = pendingAfterNotifications
        pendingAfterNotifications = null
        action?.invoke()
    }

    fun withLocalNetwork(action: () -> Unit) {
        val needsPermission = Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingAfterLocal = action
            localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            action()
        }
    }

    fun withNotifications(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingAfterNotifications = action
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun connect() {
        val host = if (showManualIp) manualIp.trim().ifBlank { null } else null
        withLocalNetwork { vm.connect(host) }
    }

    fun openWifiSettings() {
        runCatching { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
            .onFailure { showMessage("Open Wi-Fi settings from Quick Settings to join the camera.") }
    }

    val busy = cameraState is CameraConnectionState.Searching ||
        cameraState is CameraConnectionState.WaitingForCameraPrompt ||
        cameraState is CameraConnectionState.Connecting

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Shutterlink", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Built for LUMIX GX85 / GX80",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                HeroCard(cameraState, onOpenGallery, onDisconnect = { vm.disconnect() })
            }

            cameraState.let { state ->
                if (state is CameraConnectionState.Searching ||
                    state is CameraConnectionState.WaitingForCameraPrompt ||
                    state is CameraConnectionState.Connecting
                ) {
                    item { ConnectionInProgressCard(state, onCancel = { vm.disconnect() }) }
                }
                if (state is CameraConnectionState.Failed) {
                    item {
                        ConnectionFailedCard(
                            message = state.message,
                            onRetry = { connect() },
                            onUseIp = { showManualIp = true },
                        )
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Browse camera", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "See photos and videos from the GX85/GX80 card, download them to DCIM/Shutterlink, and import new items straight to Immich.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HomeStep(1, "On the GX85/GX80: Wi-Fi → New Connection → Remote Shooting & View.")
                        HomeStep(2, "Join the camera’s Wi-Fi network from this phone.")
                        HomeStep(3, "Connect here, then accept the connection prompt on the camera screen.")
                        settings.lastCameraHost?.let { last ->
                            Text(
                                "Last camera address: $last",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (showManualIp) {
                            OutlinedTextField(
                                value = manualIp,
                                onValueChange = { manualIp = it },
                                label = { Text("Camera IP address") },
                                placeholder = { Text("192.168.54.1") },
                                supportingText = { Text("Direct camera Wi-Fi usually uses 192.168.54.1. On home Wi-Fi use the camera’s assigned address.") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(onClick = { openWifiSettings() }, modifier = Modifier.weight(1f)) {
                                Text("Wi-Fi settings")
                            }
                            Button(onClick = { connect() }, enabled = !busy, modifier = Modifier.weight(1f)) {
                                Text(if (cameraState is CameraConnectionState.Connected) "Reconnect" else "Connect")
                            }
                        }
                        TextButton(onClick = { showManualIp = !showManualIp }) {
                            Text(if (showManualIp) "Hide camera IP" else "Connect by IP instead")
                        }
                    }
                }
            }

            item {
                LiveTransferCard(
                    state = liveState,
                    onStart = {
                        withLocalNetwork {
                            withNotifications { vm.startLive(context) }
                        }
                    },
                    onStop = { vm.stopLive(context) },
                )
            }

            if (importState !is ImportState.Idle || counts.waiting + counts.authRequired + counts.failed + counts.interrupted > 0) {
                item {
                    UploadsAndImportCard(
                        importState = importState,
                        counts = counts,
                        immichConfigured = settings.immichConfigured,
                        onOpenGallery = onOpenGallery,
                        onOpenSettings = onOpenSettings,
                        onCancelImport = { vm.cancelImport() },
                        onClearImport = { vm.clearImportResult() },
                        onRetryUploads = { vm.retryUploads() },
                    )
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun HomeStep(number: Int, text: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StepNumber(number)
        Text(text = text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun HeroCard(
    state: CameraConnectionState,
    onOpenGallery: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val connected = state as? CameraConnectionState.Connected
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (connected != null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected != null) {
                Text("Connected", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(
                    cameraDisplayName(connected.cameraKey),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    "${connected.cameraKey} · ${connected.host} · ${connected.totalItems} item${if (connected.totalItems == 1) "" else "s"} on the card",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onOpenGallery) { Text("Open gallery") }
                    TextButton(onClick = onDisconnect) { Text("Disconnect") }
                }
            } else {
                Text("GX85-ready Wi-Fi transfer", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(
                    "Your LUMIX card, without the SD card reader",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    "Built around the GX85/GX80 Wi-Fi protocol. Browse, download, or receive photos live, and stage new shots for Immich when you are back on home Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
private fun ConnectionInProgressCard(
    state: CameraConnectionState,
    onCancel: () -> Unit,
) {
    val prompt = state is CameraConnectionState.WaitingForCameraPrompt
    val message = when (state) {
        is CameraConnectionState.Searching -> state.message
        is CameraConnectionState.WaitingForCameraPrompt -> state.message
        is CameraConnectionState.Connecting -> state.message
        else -> ""
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (prompt) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (prompt) {
                Text(
                    "Accept on your GX85",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            Text(message, style = MaterialTheme.typography.bodyLarge)
            if (prompt) {
                Text(
                    "The camera is showing a connection prompt. Press Yes/Set on the camera, keep it awake, and Shutterlink will continue automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

@Composable
private fun ConnectionFailedCard(
    message: String,
    onRetry: () -> Unit,
    onUseIp: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Text("Couldn’t connect", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            }
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetry) { Text("Retry") }
                TextButton(onClick = onUseIp) { Text("Use camera IP") }
            }
        }
    }
}

@Composable
private fun LiveTransferCard(
    state: LiveTransferState,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Live transfer", style = MaterialTheme.typography.titleLarge)
            Text(
                "Take a photo and let the GX85/GX80 send it straight to Shutterlink. Receiving keeps running in the background with a notification.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HomeStep(1, "On the camera: Wi-Fi → Send Images While Recording → Smartphone → Direct → Manual Connection.")
            HomeStep(2, "Start listening here, then choose “Shutterlink” on the camera screen.")
            when (state) {
                LiveTransferState.Idle -> Button(onClick = onStart) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Start listening")
                }
                LiveTransferState.Starting -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Starting the camera listener…", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onStop) { Text("Stop") }
                }
                is LiveTransferState.Listening -> {
                    Text(
                        "Listening on ${state.deviceIp}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        when {
                            state.cameraConnected && state.lastReceived != null -> "Camera connected · last photo ${state.lastReceived} · ${state.receivedCount} received"
                            state.cameraConnected -> "Camera connected · waiting for the next photo"
                            else -> "Waiting for the camera to connect…"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    state.lastError?.let { error ->
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    FilledTonalButton(onClick = onStop) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Stop listening")
                    }
                }
                is LiveTransferState.Error -> {
                    Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Button(onClick = onStart) { Text("Try again") }
                }
            }
        }
    }
}

@Composable
private fun UploadsAndImportCard(
    importState: ImportState,
    counts: net.cheeseverse.shutterlink.data.library.LibraryCounts,
    immichConfigured: Boolean,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
    onCancelImport: () -> Unit,
    onClearImport: () -> Unit,
    onRetryUploads: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Immich", style = MaterialTheme.typography.titleLarge)
            when (importState) {
                ImportState.Idle, ImportState.Scanning -> if (importState is ImportState.Scanning) {
                    Text("Scanning the camera card…", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = onCancelImport) { Text("Stop import") }
                }
                is ImportState.Running -> {
                    Text(
                        "Importing ${importState.currentName}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${importState.imported + importState.queued} queued · ${importState.skipped} already in Immich · ${importState.scanned}/${importState.totalScanned} scanned",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (importState.totalScanned > 0) {
                        LinearProgressIndicator(
                            progress = { (importState.scanned.toFloat() / importState.totalScanned.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    TextButton(onClick = onCancelImport) { Text("Stop import") }
                }
                is ImportState.Marking -> {
                    Text(
                        "Marking camera items as already in Immich",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${importState.marked} marked · ${importState.scanned}/${importState.totalScanned} scanned",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (importState.totalScanned > 0) {
                        LinearProgressIndicator(
                            progress = { (importState.scanned.toFloat() / importState.totalScanned.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    TextButton(onClick = onCancelImport) { Text("Stop marking") }
                }
                is ImportState.Completed -> {
                    Text(importState.message, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onClearImport) { Text("Dismiss") }
                        if (immichConfigured) TextButton(onClick = onOpenGallery) { Text("Open gallery") }
                    }
                }
                is ImportState.Error -> {
                    Text(importState.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onClearImport) { Text("Dismiss") }
                }
            }

            if (counts.waiting > 0) {
                Text(
                    "${counts.waiting} item${if (counts.waiting == 1) "" else "s"} waiting to upload to Immich. They upload automatically on Wi-Fi with internet — never over the camera hotspot.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (counts.authRequired > 0) {
                Text(
                    "${counts.authRequired} item${if (counts.authRequired == 1) "" else "s"} need attention: Immich rejected the API key. Fix it in Settings and they will be queued again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (counts.failed > 0) {
                Text(
                    "${counts.failed} item${if (counts.failed == 1) "" else "s"} failed permanently. They stay staged until you retry or clear app storage.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (counts.interrupted > 0) {
                Text(
                    "${counts.interrupted} import${if (counts.interrupted == 1) "" else "s"} were interrupted. Partial downloads are kept for resume.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (counts.waiting + counts.authRequired + counts.failed + counts.interrupted > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onRetryUploads) { Text("Retry uploads") }
                    TextButton(onClick = onOpenSettings) { Text("Immich settings") }
                }
            }
            if (counts.waiting + counts.authRequired + counts.failed + counts.interrupted == 0 && importState is ImportState.Idle) {
                // Nothing pending.
            }
        }
    }
}
