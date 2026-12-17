package com.vaulthealth.exporter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.vaulthealth.exporter.domain.ScheduleCadence
import com.vaulthealth.exporter.hc.SdkAvailability
import com.vaulthealth.exporter.storage.db.ExportRecordEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class Tone { GOOD, INFO, WARN, BAD }

private data class StatusView(val headline: String, val detail: String, val tone: Tone)

@Composable
fun HomeScreen(
    state: UiState,
    onSelectFolder: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestHistory: () -> Unit,
    onRequestBackground: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onGrantRoute: (String) -> Unit,
    onSnapshotPreset: (Int) -> Unit,
    onSnapshotAllTime: () -> Unit,
    onSnapshotCustom: (LocalDate, LocalDate) -> Unit,
    onExportNow: () -> Unit,
    onSetCadence: (ScheduleCadence) -> Unit,
    onSetWatcher: (Int) -> Unit,
    onSetSummaries: (Boolean) -> Unit,
    onSetRoutes: (Boolean) -> Unit,
    onSetSyncEnabled: (Boolean) -> Unit,
    onSaveSyncAndSync: (String, String) -> Unit,
    onSyncNow: () -> Unit,
    onToggleType: (String) -> Unit,
    onAllTypes: () -> Unit,
    onNoTypes: () -> Unit,
    onVerify: () -> Unit,
    onRefresh: () -> Unit,
) {
    var showTypes by remember { mutableStateOf(false) }
    val status = statusView(state)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Vault Health Exporter", style = MaterialTheme.typography.titleLarge)

        StatusCard(state, status)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.fillMaxWidth(0.68f)) {
                        KeyValue("Folder", state.vaultName ?: "none chosen")
                        KeyValue("Writable", if (state.vaultWritable) "✓ yes" else "✗ no")
                    }
                    OutlinedButton(onClick = onSelectFolder) { Text("Change") }
                }
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.fillMaxWidth(0.68f)) {
                        Text(
                            "Health Connect access",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "${state.grantedCount} of ${state.totalCount} data types allowed",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (state.missingTypes.isNotEmpty()) {
                            Text(
                                "Missing: ${state.missingTypes.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(onClick = onRequestPermissions) { Text("Grant") }
                }
                if (state.historyGranted) {
                    Text("History access: ✓ allowed", style = MaterialTheme.typography.bodySmall)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("History access", Modifier.fillMaxWidth(0.68f))
                        OutlinedButton(onClick = onRequestHistory) { Text("Grant") }
                    }
                }
                if (state.backgroundGranted) {
                    Text("Background access: ✓ allowed", style = MaterialTheme.typography.bodySmall)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Background access", Modifier.fillMaxWidth(0.68f))
                        OutlinedButton(onClick = onRequestBackground) { Text("Grant") }
                    }
                }
                Text(
                    "GPS route access: " + if (state.routesGranted) "✓ allowed" else "not granted yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.routesGranted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = onOpenHealthConnect) { Text("Open Health Connect") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Export", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Export new changes now",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onExportNow, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                    Text("Check Health Connect for changes")
                }
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Text("Full snapshot", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onSnapshotPreset(30) }) { Text("30d") }
                    OutlinedButton(onClick = { onSnapshotPreset(90) }) { Text("90d") }
                    OutlinedButton(onClick = { onSnapshotPreset(365) }) { Text("365d") }
                    OutlinedButton(onClick = onSnapshotAllTime) { Text("All time") }
                }
                CustomRange(onSnapshotCustom)
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Text("Automatic checks while running", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CadenceChip("Off", state.watcherSeconds == 0) { onSetWatcher(0) }
                    CadenceChip("1m", state.watcherSeconds == 60) { onSetWatcher(60) }
                    CadenceChip("5m", state.watcherSeconds == 300) { onSetWatcher(300) }
                    CadenceChip("15m", state.watcherSeconds == 900) { onSetWatcher(900) }
                }
                Text("Scheduled backup", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CadenceChip("Off", state.cadence == ScheduleCadence.NONE) { onSetCadence(ScheduleCadence.NONE) }
                    CadenceChip("Daily", state.cadence == ScheduleCadence.DAILY) { onSetCadence(ScheduleCadence.DAILY) }
                    CadenceChip("Weekly", state.cadence == ScheduleCadence.WEEKLY) { onSetCadence(ScheduleCadence.WEEKLY) }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Export options", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Daily summaries", Modifier.fillMaxWidth(0.42f))
                    CadenceChip("On", state.summariesEnabled) { onSetSummaries(true) }
                    CadenceChip("Off", !state.summariesEnabled) { onSetSummaries(false) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("GPS routes", Modifier.fillMaxWidth(0.42f))
                    CadenceChip("On", state.routesEnabled) { onSetRoutes(true) }
                    CadenceChip("Off", !state.routesEnabled) { onSetRoutes(false) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Record types ${state.enabledTypeCount}/${state.allTypes.size}",
                        Modifier.fillMaxWidth(0.42f),
                    )
                    OutlinedButton(onClick = { showTypes = true }) { Text("Choose") }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Server sync (optional)", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Push exports directly to your TrueNAS server for immediate import. Local files are still saved for Syncthing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CadenceChip("On", state.syncEnabled) { onSetSyncEnabled(true) }
                    CadenceChip("Off", !state.syncEnabled) { onSetSyncEnabled(false) }
                }
                var syncUrl by remember(state.syncUrl) { mutableStateOf(state.syncUrl) }
                var syncToken by remember(state.syncToken) { mutableStateOf(state.syncToken) }
                OutlinedTextField(
                    value = syncUrl,
                    onValueChange = { syncUrl = it },
                    label = { Text("Server URL") },
                    placeholder = { Text("https://truenas-scale.springbok-quail.ts.net:9445") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = syncToken,
                    onValueChange = { syncToken = it },
                    label = { Text("Upload token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSaveSyncAndSync(syncUrl, syncToken) },
                        enabled = !state.syncing,
                    ) {
                        Text(if (state.syncing) "Syncing…" else "Save & sync now")
                    }
                    OutlinedButton(onClick = onSyncNow, enabled = !state.syncing) {
                        Text("Sync now")
                    }
                }
                if (state.lastUploadAt != null) {
                    Text(
                        "Last server sync: ${friendlyTime(state.lastUploadAt)} · ${state.lastUploadMessage ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.lastUploadOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        if (showTypes) {
            TypesDialog(
                allTypes = state.allTypes,
                selectedTypes = state.selectedTypes,
                onToggle = onToggleType,
                onAll = onAllTypes,
                onNone = onNoTypes,
                onDismiss = { showTypes = false },
            )
        }

        if (state.routeImportSessionId != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("GPS routes need access", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Some workouts have GPS routes stored in Health Connect, but route access has not been granted yet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (state.pendingRoutes.isNotEmpty()) "${state.pendingRoutes.size} sessions waiting" else "Route access needed",
                            Modifier.fillMaxWidth(0.6f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = { onGrantRoute(state.routeImportSessionId) }) {
                            Text(if (state.routesGranted) "Export routes" else "Grant & export")
                        }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Recent exports", style = MaterialTheme.typography.titleSmall)
                if (state.history.isEmpty()) {
                    Text(
                        "Nothing exported yet. Run a snapshot or check for changes above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.history.forEach { entry -> HistoryRow(entry) }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRefresh) { Text("Refresh") }
            OutlinedButton(onClick = onVerify) { Text("Verify files") }
        }
        if (state.status.isNotBlank() && !state.busy) {
            Text(
                state.status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusCard(state: UiState, view: StatusView) {
    val container = when (view.tone) {
        Tone.GOOD -> MaterialTheme.colorScheme.primaryContainer
        Tone.INFO -> MaterialTheme.colorScheme.surfaceVariant
        Tone.WARN -> MaterialTheme.colorScheme.tertiaryContainer
        Tone.BAD -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when (view.tone) {
        Tone.GOOD -> MaterialTheme.colorScheme.onPrimaryContainer
        Tone.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
        Tone.WARN -> MaterialTheme.colorScheme.onTertiaryContainer
        Tone.BAD -> MaterialTheme.colorScheme.onErrorContainer
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(view.headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(view.detail, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = content.copy(alpha = 0.25f))
            StatusLine(
                "Last snapshot",
                state.lastSnapshotAt?.let {
                    friendlyTime(it) + (state.lastSnapshotRecords?.let { n -> " · ${formatCount(n)} records" } ?: "")
                } ?: "Never — run a snapshot",
                content,
            )
            StatusLine(
                "Last changes",
                state.lastDeltaAt?.let {
                    friendlyTime(it) + (state.lastDeltaRecords?.let { n -> " · ${formatCount(n)} records" } ?: "")
                } ?: "None exported yet",
                content,
            )
            StatusLine(
                "GPS routes",
                state.lastRouteAt?.let {
                    friendlyTime(it) + (state.lastRouteCount?.let { n -> " · ${formatCount(n)} routes" } ?: "")
                } ?: "No route export yet",
                content,
            )
            StatusLine(
                "Server sync",
                when {
                    !state.syncEnabled -> "Off — local files only"
                    state.syncing -> "Uploading to server…"
                    state.lastUploadAt != null -> friendlyTime(state.lastUploadAt) + " · " + (state.lastUploadMessage ?: "")
                    else -> "On — no upload yet"
                },
                content,
            )
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String, color: Color) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.fillMaxWidth(0.38f), style = MaterialTheme.typography.bodySmall, color = color.copy(alpha = 0.75f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun statusView(state: UiState): StatusView {
    val lastWatchFailed = state.lastWatchMessage?.startsWith("Export failed", ignoreCase = true) == true
    val lastWatchExported = state.lastWatchMessage?.startsWith("Exported", ignoreCase = true) == true
    val manualFailed = state.status.contains("failed", ignoreCase = true)
    return when {
        state.busy -> StatusView("Exporting…", state.status.ifBlank { "Reading Health Connect and writing files…" }, Tone.INFO)
        state.syncing -> StatusView("Syncing to server…", "Uploading export files to your TrueNAS server.", Tone.INFO)
        state.availability != SdkAvailability.AVAILABLE -> StatusView(
            "Health Connect unavailable",
            if (state.availability == SdkAvailability.UPDATE_REQUIRED) "Update Health Connect on the phone first." else "This device does not support Health Connect.",
            Tone.BAD,
        )
        state.vaultName == null -> StatusView("Choose an export folder", "Pick a folder that Syncthing syncs to your server.", Tone.WARN)
        !state.vaultWritable -> StatusView("Folder is not writable", "Tap Change and choose the folder again.", Tone.BAD)
        state.grantedCount < state.totalCount -> StatusView(
            "Health Connect access incomplete",
            "${state.totalCount - state.grantedCount} data types still need permission. Tap Grant.",
            Tone.WARN,
        )
        state.tokenWarning != null -> StatusView("Snapshot needed", state.tokenWarning, Tone.WARN)
        lastWatchFailed || manualFailed -> StatusView(
            "Export problem",
            state.lastWatchMessage ?: state.status.ifBlank { "Check the message below and retry." },
            Tone.BAD,
        )
        state.watcherSeconds > 0 && state.lastWatchAt != null -> {
            if (lastWatchExported) {
                StatusView("Exported just now", "${friendlyTime(state.lastWatchAt)} · ${state.lastWatchMessage}", Tone.GOOD)
            } else {
                StatusView("All caught up", "Checked ${friendlyTime(state.lastWatchAt)} · ${state.lastWatchMessage ?: "no new changes"}", Tone.GOOD)
            }
        }
        state.watcherSeconds > 0 -> StatusView(
            "Watching Health Connect",
            "Automatic check every ${watchLabel(state.watcherSeconds)} — waiting for first check.",
            Tone.INFO,
        )
        state.cadence != ScheduleCadence.NONE -> StatusView(
            "Scheduled backup on",
            "${cadenceLabel(state.cadence)} export is scheduled. " +
                (state.lastDeltaAt?.let { "Last changes: ${friendlyTime(it)}." } ?: ""),
            Tone.INFO,
        )
        state.lastDeltaAt != null || state.lastSnapshotAt != null -> StatusView(
            "Manual exports only",
            "Automatic checks are off. Turn on an automatic check below to export new data automatically.",
            Tone.INFO,
        )
        else -> StatusView("Ready to export", "Run a snapshot to export all history, or turn on automatic checks.", Tone.INFO)
    }
}

@Composable
private fun HistoryRow(entry: ExportRecordEntity) {
    val label = when (entry.kind) {
        "snapshot" -> "Snapshot"
        "delta" -> "New changes"
        "route" -> "GPS routes"
        else -> entry.kind
    }
    val detail = when (entry.kind) {
        "snapshot" -> "${formatCount(entry.recordCount)} records"
        "delta" -> buildString {
            append(formatCount(entry.upserts))
            append(" changed")
            if (entry.deletions > 0) append(" · ${formatCount(entry.deletions)} deleted")
            if (entry.summaries > 0) append(" · ${formatCount(entry.summaries)} summaries")
        }
        "route" -> "${formatCount(entry.recordCount)} routes"
        else -> "${formatCount(entry.recordCount)} records"
    }
    Column(Modifier.padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(friendlyTime(entry.createdAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "$detail · ${if (entry.verified) "verified ✓" else "unverified"} · ${shortName(entry.fileName)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun KeyValue(label: String, value: String) {
    Row {
        Text(label, Modifier.fillMaxWidth(0.38f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CadenceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(text) })
}

private fun parseInstant(iso: String?): Instant? =
    iso?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun friendlyTime(iso: String?): String {
    val instant = parseInstant(iso) ?: return "never"
    val zone = ZoneId.systemDefault()
    val dt = instant.atZone(zone)
    val today = LocalDate.now(zone)
    val time = dt.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (dt.toLocalDate()) {
        today -> "Today $time"
        today.minusDays(1) -> "Yesterday $time"
        else -> dt.format(DateTimeFormatter.ofPattern("d MMM HH:mm"))
    }
}

private fun formatCount(n: Int): String = String.format(Locale.getDefault(), "%,d", n)

private fun watchLabel(seconds: Int): String = when (seconds) {
    60 -> "1 min"
    300 -> "5 min"
    900 -> "15 min"
    else -> "${seconds}s"
}

private fun cadenceLabel(cadence: ScheduleCadence): String = when (cadence) {
    ScheduleCadence.DAILY -> "Daily"
    ScheduleCadence.WEEKLY -> "Weekly"
    ScheduleCadence.NONE -> "Off"
}

private fun shortName(fileName: String?): String {
    if (fileName.isNullOrBlank()) return "none"
    return fileName.removePrefix("health-connect-").removePrefix("health-connect").trimStart('-')
        .ifBlank { fileName }
}

@Composable
private fun CustomRange(onSnapshotCustom: (LocalDate, LocalDate) -> Unit) {
    var start by remember { mutableStateOf("") }
    var end by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = start,
            onValueChange = { start = it },
            label = { Text("From") },
            placeholder = { Text("YYYY-MM-DD") },
            singleLine = true,
            isError = error,
            modifier = Modifier.fillMaxWidth(0.4f),
        )
        OutlinedTextField(
            value = end,
            onValueChange = { end = it },
            label = { Text("To") },
            placeholder = { Text("YYYY-MM-DD") },
            singleLine = true,
            isError = error,
            modifier = Modifier.fillMaxWidth(0.4f),
        )
        Button(onClick = {
            error = try {
                onSnapshotCustom(LocalDate.parse(start), LocalDate.parse(end))
                false
            } catch (t: Throwable) {
                true
            }
        }) { Text("Run") }
    }
}

@Composable
private fun TypesDialog(
    allTypes: List<String>,
    selectedTypes: Set<String>,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
    onNone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val effective = if (selectedTypes.isEmpty()) allTypes.toSet() else selectedTypes
    Dialog(onDismissRequest = onDismiss) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Export these types", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onAll) { Text("All") }
                    TextButton(onClick = onNone) { Text("None") }
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(allTypes) { type ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = type in effective, onCheckedChange = { onToggle(type) })
                            Text(type, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
