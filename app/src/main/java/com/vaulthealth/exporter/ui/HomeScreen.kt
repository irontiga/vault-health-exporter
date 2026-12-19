@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.vaulthealth.exporter.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.vaulthealth.core.sync.Receiver
import com.vaulthealth.core.sync.Transfer
import com.vaulthealth.exporter.BuildConfig
import com.vaulthealth.exporter.domain.ScheduleCadence
import com.vaulthealth.exporter.hc.SdkAvailability
import com.vaulthealth.exporter.storage.db.ExportRecordEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun HomeScreen(
    state: UiState,
    onSelectFolder: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestHistory: () -> Unit,
    onRequestBackground: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onGrantRoute: (String) -> Unit,
    onExportReadableRoutes: () -> Unit,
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
    onVerify: () -> Unit,
    onRefresh: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(0) }
    var showWorkouts by rememberSaveable { mutableStateOf(false) }
    var showTypes by rememberSaveable { mutableStateOf(false) }
    val idle = !state.busy && !state.syncing
    val available = state.availability == SdkAvailability.AVAILABLE
    val ready = available && state.vaultWritable && state.grantedCount > 0
    val overview = rememberScrollState()
    val settings = rememberScrollState()
    val activity = androidx.compose.foundation.lazy.rememberLazyListState()

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.imePadding().widthIn(max = 640.dp).padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Pulse(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(Color(0xFF073D39)))
                Spacer(Modifier.width(10.dp))
                Text("Vault Health", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 21.sp)
                Small("v${BuildConfig.VERSION_NAME}")
            }
            Tabs(listOf("Overview", "Activity", "Settings"), page) { page = it }
            if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            if (state.status.isNotBlank() || state.syncing) {
                Text(
                    if (state.syncing) "Checking export files against the receiver…" else state.status,
                    Modifier.padding(top = 10.dp).heightIn(max = 100.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when (page) {
                0 -> Column(
                    Modifier.weight(1f).verticalScroll(overview).padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val action = when {
                        !available -> "Open Health Connect" to onOpenHealthConnect
                        !state.vaultWritable -> "Choose folder" to onSelectFolder
                        state.grantedCount == 0 -> "Grant access" to onRequestPermissions
                        state.tokenWarning != null -> "Export last 30 days" to { onSnapshotPreset(30) }
                        else -> "Check for changes" to onExportNow
                    }
                    Hero(state, action.first, idle, action.second)
                    if (ready && state.tokenWarning != null) {
                        Panel("Start with a snapshot") {
                            Small(state.tokenWarning)
                            TextButton(onClick = { page = 2 }) { Text("Choose a different date range") }
                        }
                    }
                    if (state.syncEnabled) {
                        ReceiverStatus(state, onSyncNow) { page = 2 }
                    }
                    if (state.history.isNotEmpty()) {
                        Panel("Recent exports", "All activity", { page = 1 }) {
                            state.history.take(3).forEachIndexed { index, item ->
                                if (index > 0) HorizontalDivider()
                                ExportRow(item, state)
                            }
                        }
                    }
                    Panel("Automatic exports", "Manage", { page = 2 }) {
                        Small("Watcher  ·  " + if (state.watcherSeconds == 0) "Off" else "Every ${state.watcherSeconds / 60} min")
                        if (state.lastWatchAt != null) {
                            Text("${friendlyTime(state.lastWatchAt)}  ·  ${state.lastWatchMessage.orEmpty()}",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        Small("Schedule  ·  ${cadenceLabel(state.cadence)}")
                        if (!state.syncEnabled) Small("Server sync is off. Files stay in your chosen folder.")
                    }
                    if (state.pendingRoutes.isNotEmpty()) {
                        Panel("GPS requests · Experimental") {
                            Small("${state.pendingRoutes.size} workouts need individual approval. Choose one to request its route.")
                            OutlinedButton({ showWorkouts = true }, enabled = ready && idle) { Text("Choose workout") }
                        }
                    }
                }
                1 -> ActivityFeed(state, activity)
                else -> Column(
                    Modifier.weight(1f).verticalScroll(settings).padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Panel("Folder & access", "Refresh", onRefresh) {
                        Setting("Export folder", state.vaultName ?: "Choose a private folder", "Change", idle, onSelectFolder)
                        if (state.vaultName != null && !state.vaultWritable) Warning("Folder unavailable. Choose it again.")
                        Setting("Health Connect", "${state.grantedCount} of ${state.totalCount} types allowed",
                            "Grant", available, onRequestPermissions)
                        if (state.missingTypes.isNotEmpty()) {
                            Small("Selected without access  ·  ${state.missingTypes.joinToString(", ")}")
                        }
                        Setting("Older than 30 days", if (state.historyGranted) "Allowed" else "History permission",
                            "Grant", !state.historyGranted && available, onRequestHistory)
                        Setting("Background reads", if (state.backgroundGranted) "Allowed" else "For scheduled checks",
                            "Grant", !state.backgroundGranted && available, onRequestBackground)
                        OutlinedButton(onOpenHealthConnect) { Text("Open Health Connect") }
                    }
                    Panel("Full snapshot") {
                        Small("Choose the days to include, ending today. Larger ranges can take a while.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(30, 90, 365).forEach { days ->
                                OutlinedButton({ onSnapshotPreset(days) }, enabled = ready && idle) { Text("${days}d") }
                            }
                            OutlinedButton(onSnapshotAllTime, enabled = ready && idle) { Text("All time") }
                        }
                        CustomRange(ready && idle, onSnapshotCustom)
                        HorizontalDivider()
                        Small("Check the last snapshot and changes file against their local checksums.")
                        OutlinedButton(onVerify, enabled = idle && state.vaultWritable) { Text("Verify files") }
                    }
                    Panel("Automation") {
                        Small("Watcher  ·  Keeps a notification active and uses more battery.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0, 60, 300, 900).forEach { seconds ->
                                FilterChip(state.watcherSeconds == seconds, { onSetWatcher(seconds) },
                                    { Text(if (seconds == 0) "Off" else "${seconds / 60}m") })
                            }
                        }
                        Small("Scheduled backup")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ScheduleCadence.values().forEach { cadence ->
                                FilterChip(state.cadence == cadence, { onSetCadence(cadence) }, { Text(cadenceLabel(cadence)) })
                            }
                        }
                    }
                    Panel("Export options") {
                        Setting("Record types", "${state.enabledTypeCount} of ${state.allTypes.size} selected",
                            "Choose", idle, { showTypes = true })
                        Toggle("Daily summaries", state.summariesEnabled, idle, onSetSummaries)
                        Toggle("GPS routes", state.routesEnabled, idle, onSetRoutes)
                        if (state.routesEnabled) {
                            val selected = state.selectedTypes.isEmpty() || "ExerciseSession" in state.selectedTypes
                            if (!selected) Small("Select ExerciseSession in Record types to export routes.")
                            Text("Individual routes · Experimental", fontWeight = FontWeight.SemiBold)
                            Small("Only workouts needing permission from the last year are listed. Refresh under Folder & access after a workout.")
                            OutlinedButton({ showWorkouts = true }, enabled = selected && ready && idle) {
                                Text("Choose workout (${state.pendingRoutes.size})")
                            }
                            HorizontalDivider()
                            Small("For already accessible GPS data, export all readable routes from the last year. Manage ongoing access in Health Connect.")
                            OutlinedButton(onExportReadableRoutes, enabled = selected && ready && idle) {
                                Text("Export readable routes")
                            }
                        }
                    }
                    SyncSettings(state, onSetSyncEnabled, onSaveSyncAndSync, onSyncNow)
                }
            }
        }
    }
    if (showWorkouts && state.routesEnabled) {
        WorkoutPicker(state, onDismiss = { showWorkouts = false }) { id ->
            showWorkouts = false
            onGrantRoute(id)
        }
    }
    if (showTypes) TypesDialog(state.allTypes, state.selectedTypes, onToggleType, onAllTypes) { showTypes = false }
}

@Composable
internal fun Tabs(labels: List<String>, index: Int, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant).padding(4.dp)) {
        labels.forEachIndexed { i, label ->
            val active = i == index
            Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                .semantics { selected = active }.clickable { change(i) }.heightIn(min = 44.dp),
                contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun Panel(title: String, action: String? = null, click: () -> Unit = {}, body: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (action != null) TextButton(click, contentPadding = PaddingValues(horizontal = 4.dp)) { Text(action) }
            }
            body()
        }
    }
}

@Composable
internal fun Small(value: String) {
    Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Warning(value: String) {
    Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Setting(title: String, value: String, action: String, enabled: Boolean, click: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Small(value)
        }
        TextButton(click, enabled = enabled) { Text(action) }
    }
}

@Composable
private fun Toggle(title: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, change, enabled = enabled)
    }
}

@Composable
private fun SyncSettings(state: UiState, toggle: (Boolean) -> Unit, save: (String, String) -> Unit, sync: () -> Unit) {
    var url by rememberSaveable(state.syncUrl) { mutableStateOf(state.syncUrl) }
    // Do not put the secret in saved instance state or silently forward it to another host.
    var token by remember(state.syncToken, state.syncUrl) { mutableStateOf("") }
    val base = url.trim().trimEnd('/')
    val same = base == state.syncUrl.trimEnd('/')
    val credential = if (same && token.isBlank()) state.syncToken else token
    val idle = !state.syncing && !state.busy
    val valid = Receiver.validBase(base) && Receiver.validToken(credential.trim())
    Panel("Server sync") {
        Small("Sends all eligible exports in this folder, including existing snapshots and saved GPS routes. Markdown summaries stay local.")
        if (state.syncEnabled) {
            Text("Active  ·  ${state.syncUrl}", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton({ toggle(false) }) { Text("Turn off sync") }
        }
        OutlinedTextField(url, { url = it; token = "" }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("HTTPS base URL") }, placeholder = { Text("https://vault.example.org") },
            isError = url.isNotBlank() && !Receiver.validBase(base))
        OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(if (same && state.syncToken.isNotEmpty()) "Replace saved token" else "Upload token") },
            visualTransformation = PasswordVisualTransformation())
        if (!same && state.syncUrl.isNotBlank()) Small("Enter the token for this new address. Saving will check all files again.")
        if (state.syncEnabled && same && token.isEmpty()) {
            Button(sync, Modifier.fillMaxWidth(), enabled = idle && valid) { Text("Recheck all files") }
        } else {
            Button({ save(base, credential) }, Modifier.fillMaxWidth(), enabled = idle && valid && state.vaultWritable) {
                Text("Save & sync now")
            }
        }
        if (state.lastUploadAt != null) {
            Small("Last scan  ·  ${friendlyTime(state.lastUploadAt)}")
            if (state.lastUploadOk) Small(state.lastUploadMessage.orEmpty()) else Warning(state.lastUploadMessage.orEmpty())
        }
    }
}

@Composable
private fun CustomRange(enabled: Boolean, run: (LocalDate, LocalDate) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var start by rememberSaveable { mutableStateOf("") }
    var end by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    TextButton({ open = !open }) { Text(if (open) "Hide custom dates" else "Custom date range") }
    if (open) {
        OutlinedTextField(start, { start = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("From · YYYY-MM-DD") })
        OutlinedTextField(end, { end = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("To · YYYY-MM-DD") })
        val first = runCatching { LocalDate.parse(start) }.getOrNull()
        val last = runCatching { LocalDate.parse(end) }.getOrNull()
        val valid = first != null && last != null && first <= last
        if (!valid && start.isNotEmpty()) Warning("Enter valid dates in chronological order.")
        Button({ run(first!!, last!!) }, enabled = enabled && valid) { Text("Export range") }
    }
}

@Composable
private fun TypesDialog(
    allTypes: List<String>,
    selectedTypes: Set<String>,
    onToggle: (String) -> Unit,
    onAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val effective = if (selectedTypes.isEmpty()) allTypes.toSet() else selectedTypes
    Dialog(onDismissRequest = onDismiss) {
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Export these types", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onAll) { Text("All") }
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                Small("Keep at least one type. Changes require a new snapshot.")
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(allTypes) { type ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = type in effective, enabled = effective.size > 1 || type !in effective, onCheckedChange = { onToggle(type) })
                            Text(type, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkoutPicker(state: UiState, onDismiss: () -> Unit, choose: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a workout") },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Small("Experimental · Share one GPS route with Vault Health Exporter. Health Connect may also offer ongoing access.")
                    if (state.syncEnabled) {
                        Small("Server sync is on. The saved route, including precise location, will be sent to your configured receiver.")
                    } else {
                        Small("GPS points are saved in your export folder and can be uploaded if you enable sync later.")
                    }
                }
                if (state.pendingRoutes.isEmpty()) {
                    item { Text("No workouts awaiting consent. Check exercise access, try refreshing or export already readable routes.") }
                }
                items(state.pendingRoutes, key = { it.sessionId }) { workout ->
                    HorizontalDivider()
                    Text(friendlyTime(workout.startTime), fontWeight = FontWeight.Bold)
                    Small(workout.title)
                    OutlinedButton({ choose(workout.sessionId) }, Modifier.fillMaxWidth(),
                        enabled = !state.busy && !state.syncing && state.vaultWritable) {
                        Text("Request this route")
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
    )
}
