package net.cheeseverse.shutterlink.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import net.cheeseverse.shutterlink.ShutterlinkApplication
import net.cheeseverse.shutterlink.data.library.LibraryCounts
import net.cheeseverse.shutterlink.data.model.CameraConnectionState
import net.cheeseverse.shutterlink.data.model.GalleryPage
import net.cheeseverse.shutterlink.data.model.ImportState
import net.cheeseverse.shutterlink.data.model.LumixItem
import net.cheeseverse.shutterlink.data.model.MediaKind
import net.cheeseverse.shutterlink.data.model.cameraDisplayName
import net.cheeseverse.shutterlink.ui.components.RemoteImage
import net.cheeseverse.shutterlink.ui.viewmodels.GalleryViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    vm: GalleryViewModel,
    onOpenHome: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as ShutterlinkApplication
    val loader = app.container.remoteImages
    val ui by vm.ui.collectAsStateWithLifecycle()
    val cameraState by vm.cameraState.collectAsStateWithLifecycle()
    val importState by vm.importState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()

    val connected = cameraState as? CameraConnectionState.Connected
    val host = connected?.host.orEmpty()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showMarkAllConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(ui.message) {
        val message = ui.message ?: return@LaunchedEffect
        val uriText = ui.openUri
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = if (uriText != null) "Open" else null,
            withDismissAction = true,
        )
        vm.consumeMessage()
        vm.consumeOpenUri()
        if (result == SnackbarResult.ActionPerformed && uriText != null) {
            runCatching {
                val uri = Uri.parse(uriText)
                val mime = context.contentResolver.getType(uri) ?: "*/*"
                context.startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            }.onFailure {
                scope.launch { snackbarHostState.showSnackbar("Saved to DCIM/Shutterlink. No gallery app could open it.") }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Camera roll", style = MaterialTheme.typography.titleLarge)
                        Text(
                            connected?.let { cameraDisplayName(it.cameraKey) + " · " + it.totalItems + " items" } ?: "Not connected",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refresh() }, enabled = connected != null && !ui.loading) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh camera list")
                    }
                    IconButton(onClick = { vm.disconnect() }, enabled = connected != null) {
                        Icon(Icons.Default.Close, contentDescription = "Disconnect camera")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            ImportSection(
                importState = importState,
                settings = settings,
                counts = counts,
                canImport = connected != null,
                onStart = { vm.startImport() },
                onMarkAll = { showMarkAllConfirm = true },
                onCancel = { vm.cancelImport() },
                onClear = { vm.clearImportResult() },
                onOpenSettings = onOpenSettings,
            )

            when {
                ui.page == null && ui.loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            CircularProgressIndicator()
                            Text("Loading photos from your LUMIX…", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Reading the card list. Thumbnails load separately as they arrive.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                ui.page == null && ui.error != null -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                    Text("Couldn’t load photos", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                                Text(ui.error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                                Button(onClick = { vm.refresh() }, enabled = connected != null) { Text("Retry") }
                            }
                        }
                    }
                }

                ui.page == null -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Connect to your LUMIX camera first", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "Open the Home tab, put the GX85/GX80 in Remote Shooting & View mode, and connect to its Wi-Fi.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(onClick = onOpenHome) { Text("Go to connection") }
                        }
                    }
                }

                ui.page?.totalItems == 0 -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("No photos on the camera", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "The card list is empty. Take a photo, or refresh after the camera finishes writing.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(onClick = { vm.refresh() }) { Text("Refresh") }
                        }
                    }
                }

                else -> {
                    val page = ui.page!!
                    if (ui.loading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (ui.error != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(ui.error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                                TextButton(onClick = { vm.loadPage(page.pageIndex) }) { Text("Retry") }
                            }
                        }
                    }
                    PhotoGrid(
                        page = page,
                        host = host,
                        loader = loader,
                        dates = ui.dates,
                        onOpen = { item -> vm.openDetail(item) },
                        modifier = Modifier.weight(1f),
                    )
                    PagerBar(
                        page = page,
                        loading = ui.loading,
                        onNewer = { vm.newer() },
                        onOlder = { vm.older() },
                    )
                }
            }
        }
    }

    val detail = ui.detailItem
    if (detail != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { vm.closeDetail() },
            sheetState = sheetState,
        ) {
            DetailSheet(
                item = detail,
                host = host,
                loader = loader,
                downloading = ui.downloading,
                progress = ui.downloadProgress,
                autoUpload = settings.immichConfigured && settings.autoUpload,
                onDownload = { vm.download(detail) },
                onClose = { vm.closeDetail() },
            )
        }
    }

    if (showMarkAllConfirm) {
        AlertDialog(
            onDismissRequest = { showMarkAllConfirm = false },
            title = { Text("Mark everything as already in Immich?") },
            text = {
                Text(
                    "Every photo and video currently on the camera will be marked as already processed and skipped by future imports. Nothing is uploaded or deleted on the camera, and any staged import copies on this phone are removed."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMarkAllConfirm = false
                        vm.markAllProcessed()
                    },
                ) { Text("Mark all") }
            },
            dismissButton = {
                TextButton(onClick = { showMarkAllConfirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ImportSection(
    importState: ImportState,
    settings: net.cheeseverse.shutterlink.data.model.AppSettings,
    counts: LibraryCounts,
    canImport: Boolean,
    onStart: () -> Unit,
    onMarkAll: () -> Unit,
    onCancel: () -> Unit,
    onClear: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val active = importState is ImportState.Scanning || importState is ImportState.Running || importState is ImportState.Marking
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                !settings.immichConfigured -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Immich isn’t set up. Add your server and API key to import new photos directly to your timeline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenSettings) { Text("Set up") }
                    }
                }
                importState is ImportState.Scanning -> {
                    Text("Scanning the camera card…", style = MaterialTheme.typography.titleSmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = onCancel) { Text("Stop import") }
                }
                importState is ImportState.Running -> {
                    Text(
                        "Importing ${importState.currentName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${importState.imported + importState.queued} queued · ${importState.skipped} already in Immich · ${importState.failed} failed · ${importState.scanned}/${importState.totalScanned} scanned",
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
                    TextButton(onClick = onCancel) { Text("Stop import") }
                }
                importState is ImportState.Marking -> {
                    Text(
                        "Marking camera items as already in Immich",
                        style = MaterialTheme.typography.titleSmall,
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
                    TextButton(onClick = onCancel) { Text("Stop marking") }
                }
                importState is ImportState.Completed -> {
                    Text(importState.message, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onClear) { Text("Dismiss") }
                }
                importState is ImportState.Error -> {
                    Text(importState.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onClear) { Text("Dismiss") }
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("Import new photos to Immich", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Newest first. Downloads to private staging on camera Wi-Fi, then uploads to your Immich timeline on Wi-Fi with internet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val pending = counts.waiting
                                if (pending > 0) {
                                    Text(
                                        "$pending waiting to upload",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            FilledTonalButton(onClick = onStart, enabled = canImport && !active) { Text("Import new") }
                        }
                        TextButton(onClick = onMarkAll, enabled = canImport && !active) {
                            Text("Mark all currently on camera as already in Immich")
                        }
                    }
                }
            }
        }
    }
}

private data class DateSection(
    val key: String,
    val label: String,
    val items: List<LumixItem>,
)

private fun buildDateSections(items: List<LumixItem>, dates: Map<String, Long?>): List<DateSection> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val formatter = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.getDefault())
    // Newest first; items still waiting for a date keep their camera order at the end.
    val sorted = items.sortedWith(
        compareBy<LumixItem> { dates[it.id] == null }
            .thenByDescending { dates[it.id] ?: 0L }
    )
    val sections = sorted.groupBy { item ->
        dates[item.id]?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    }
    return sections.map { (date, group) ->
        val label = when {
            date == null -> "Date unavailable"
            date == today -> "Today · ${date.format(formatter)}"
            date == today.minusDays(1) -> "Yesterday · ${date.format(formatter)}"
            else -> date.format(formatter)
        }
        DateSection(key = date?.toString() ?: "unknown", label = label, items = group)
    }
}

@Composable
private fun PhotoGrid(
    page: GalleryPage,
    host: String,
    loader: net.cheeseverse.shutterlink.data.media.RemoteImageLoader,
    dates: Map<String, Long?>,
    onOpen: (LumixItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sections = remember(page.items, dates) { buildDateSections(page.items, dates) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 114.dp),
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        sections.forEach { section ->
            item(
                key = "header-${section.key}",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Text(
                    text = section.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
            itemsIndexed(
                items = section.items,
                key = { index, item -> "${section.key}-${item.id.ifBlank { item.title }}-$index" },
            ) { _, item ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onOpen(item) },
                    ) {
                        RemoteImage(
                            url = item.thumbUrl ?: item.previewUrl,
                            host = host,
                            loader = loader,
                            maxPx = 384,
                            contentDescription = item.title,
                            modifier = Modifier.fillMaxSize(),
                        )
                        val badge = when (item.kind) {
                            MediaKind.VIDEO -> "VIDEO"
                            MediaKind.RAW -> "RAW"
                            MediaKind.PHOTO -> null
                        }
                        if (badge != null) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.68f),
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp),
                            ) {
                                Text(
                                    badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = item.title.ifBlank { "Untitled" },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PagerBar(
    page: GalleryPage,
    loading: Boolean,
    onNewer: () -> Unit,
    onOlder: () -> Unit,
) {
    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(onClick = onNewer, enabled = page.hasNewer && !loading) {
                Text("Newer")
            }
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Page ${page.pageIndex + 1} of ${page.totalPages.coerceAtLeast(1)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "${page.totalItems} item${if (page.totalItems == 1) "" else "s"} on the camera",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = onOlder, enabled = page.hasOlder && !loading) {
                Text("Older")
            }
        }
    }
}

@Composable
private fun DetailSheet(
    item: LumixItem,
    host: String,
    loader: net.cheeseverse.shutterlink.data.media.RemoteImageLoader,
    downloading: Boolean,
    progress: Float?,
    autoUpload: Boolean,
    onDownload: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(20.dp)),
        ) {
            RemoteImage(
                url = item.previewUrl ?: item.thumbUrl,
                host = host,
                loader = loader,
                maxPx = 1600,
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            text = item.title.ifBlank { "Camera item" },
            style = MaterialTheme.typography.titleLarge,
        )
        val original = item.primaryOriginal
        val details = buildList {
            add(
                when (item.kind) {
                    MediaKind.VIDEO -> "Video"
                    MediaKind.RAW -> "RAW photo"
                    MediaKind.PHOTO -> "Photo"
                }
            )
            original?.mime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }?.let { add(it) }
            original?.size?.let { add(formatBytes(it)) }
            if (item.originals.size > 1) add("${item.originals.size} originals · default is ${item.kind.name.lowercase()}")
        }
        Text(
            details.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (downloading) {
            val current = progress
            if (current != null) {
                LinearProgressIndicator(progress = { current.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                "Downloading ${original?.url?.substringAfterLast('/')?.substringBefore('?') ?: item.title}…${current?.let { " ${(it * 100).toInt()}%" } ?: ""}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            if (autoUpload) "Downloading streams the original, validates it, saves to DCIM/Shutterlink, and queues it for Immich."
            else "Downloading streams the original, validates it, and saves it to DCIM/Shutterlink.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onDownload, enabled = !downloading, modifier = Modifier.weight(1f)) {
                Text(if (downloading) "Downloading…" else "Download")
            }
            TextButton(onClick = onClose, enabled = !downloading) { Text("Close") }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.0f KB".format(kb)
    val mb = kb / 1024.0
    return if (mb < 1024) "%.1f MB".format(mb) else "%.2f GB".format(mb / 1024.0)
}
