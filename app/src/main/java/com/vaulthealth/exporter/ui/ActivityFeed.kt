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
import com.vaulthealth.core.checksum.Sha256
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

private val Mint = Color(0xFF9FF2CB)
private val Fog = Color(0xFFC3DDD9)

@Composable
internal fun Pulse(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(.15f * w, .52f * h)
            lineTo(.33f * w, .52f * h)
            lineTo(.43f * w, .26f * h)
            lineTo(.56f * w, .74f * h)
            lineTo(.67f * w, .52f * h)
            lineTo(.85f * w, .52f * h)
        }
        drawPath(path, Mint, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun ExportRecordEntity.title() = when (kind) {
    "snapshot" -> "Snapshot"
    "route" -> "GPS routes"
    else -> "Changes"
}

private fun ExportRecordEntity.description() = when {
    status != "written" -> "Write failed"
    kind == "delta" -> "${formatCount(upserts)} new or updated  ·  ${formatCount(deletions)} deleted"
    kind == "route" -> "${formatCount(recordCount)} routes"
    else -> "${formatCount(recordCount)} records"
}

@Composable
internal fun Hero(state: UiState, button: String, enabled: Boolean, click: () -> Unit) {
    val last = state.history.firstOrNull { it.status == "written" }
    val prompt = when {
        state.availability == SdkAvailability.UPDATE_REQUIRED -> "Update Health Connect"
        state.availability != SdkAvailability.AVAILABLE -> "Health Connect unavailable"
        !state.vaultWritable -> if (state.vaultName == null) "Choose your vault" else "Reconnect your folder"
        state.grantedCount == 0 -> "Allow health access"
        state.tokenWarning != null -> "Snapshot needed"
        last == null -> "Ready to export"
        else -> null
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF0B5149), Color(0xFF072C34))))
        .padding(21.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (prompt != null) "HEALTH CONNECT" else "LAST LOCAL EXPORT", Modifier.weight(1f),
                color = Mint, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Pulse(Modifier.size(48.dp, 28.dp))
        }
        if (prompt != null) {
            Text(prompt, color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(when {
                !state.vaultWritable -> "Your exports are saved in a folder you control."
                state.grantedCount == 0 -> "Choose which health data the app can read."
                else -> "Save a baseline before checking for new records."
            }, color = Fog, style = MaterialTheme.typography.bodyMedium)
        } else if (last != null) {
            Text(formatCount(last.recordCount), color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = 44.sp, lineHeight = 48.sp, letterSpacing = (-1).sp)
            Text("${last.title()}  ·  ${friendlyTime(last.createdAt)}", color = Color.White, fontWeight = FontWeight.SemiBold)
            if (last.kind == "delta") Text(last.description(), color = Fog, style = MaterialTheme.typography.bodyMedium)
            else Text(if (last.kind == "snapshot") "Records saved" else "Routes saved", color = Fog)
            last.typeCounts?.takeIf { it.isNotBlank() }?.let { counts ->
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Fog.copy(alpha = .24f))
                val types = counts.split(" · ")
                val peak = types.first().substringAfterLast(" × ").toIntOrNull() ?: 0
                types.take(3).forEach { type ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(type.substringBeforeLast(" × "), Modifier.weight(1f), color = Fog, fontSize = 14.sp)
                        Text(type.substringAfterLast(" × "), color = Mint, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                    val count = type.substringAfterLast(" × ").toIntOrNull() ?: 0
                    if (peak > 0 && count > 0) {
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                            .background(Fog.copy(alpha = 0.16f))) {
                            Box(Modifier.fillMaxWidth(count.toFloat() / peak).fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp)).background(Mint))
                        }
                    }
                }
                if (types.size > 3) Text("+ ${types.size - 3} more in Activity", color = Fog, fontSize = 12.sp)
            }
        }
        Button(click, Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 50.dp), enabled = enabled,
            colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Color(0xFF052F2B),
                disabledContainerColor = Fog, disabledContentColor = Color(0xFF214944))) {
            Text(button, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun ReceiverStatus(state: UiState, sync: () -> Unit, settings: () -> Unit) {
    Panel("Server sync", "Manage", settings) {
        val last = state.lastSent
        if (last != null) {
            Text("Uploaded  ·  ${friendlyTime(last.at)}", color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold)
            Small("${shortName(last.path.substringAfter('/'))}  ·  ${sizeText(last.bytes)}")
        } else Small("No new upload recorded on this receiver yet.")
        HorizontalDivider()
        android.net.Uri.parse(state.syncUrl).host?.let { Small(it) }
        if (state.lastUploadAt != null) {
            Small("Last scan  ·  ${friendlyTime(state.lastUploadAt)}")
            if (state.lastUploadOk) Small(state.lastUploadMessage.orEmpty()) else Warning(state.lastUploadMessage.orEmpty())
        }
        if (!state.lastUploadOk) {
            OutlinedButton(sync, enabled = !state.busy && !state.syncing) {
                Text(if (state.lastUploadAt == null) "Sync now" else "Retry sync")
            }
        }
    }
}

@Composable
internal fun ActivityFeed(state: UiState, scroll: androidx.compose.foundation.lazy.LazyListState) {
    var tab by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(tab) { scroll.scrollToItem(0) }
    Column(Modifier.fillMaxSize().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Tabs(listOf("Local files", "Transfers"), tab) { tab = it }
        if (tab == 0) {
            Small("Latest 100 exports  ·  Tap a file for its record types and checksum.")
            LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (state.history.isEmpty()) item { Panel("No exports yet") { Small("Create your first snapshot from Overview.") } }
                items(state.history, key = { it.id }) { item ->
                    Surface(shape = RoundedCornerShape(20.dp)) {
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { ExportRow(item, state) }
                    }
                }
            }
        } else {
            Small("Last 50 transfers for the saved receiver  ·  Matches were already present. Cached checks are omitted.")
            LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (state.transfers.isEmpty()) item {
                    Panel("No transfers yet") { Small(if (state.syncEnabled) "Recheck all files under Settings." else "Enable server sync under Settings.") }
                }
                items(state.transfers) { event ->
                    Panel(event.outcome) {
                        Small("${friendlyTime(event.at)}  ·  ${sizeText(event.bytes)}")
                        Text(event.path, style = MaterialTheme.typography.bodyMedium)
                        event.error?.let { Warning(it) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExportRow(item: ExportRecordEntity, state: UiState) {
    var open by remember(item.id) { mutableStateOf(false) }
    val path = "${item.dirPath}/${item.fileName}"
    val originalKey = "$path:${item.sha256}"
    val key = remember(item.id, state.confirmed, state.transfers) {
        if (item.kind != "snapshot" || originalKey in state.confirmed) originalKey else {
            // Older snapshots stored a double hash locally. The receiver always sees the real SHA-256.
            (state.transfers.asSequence().map { it.key } + state.confirmed.asSequence()).firstOrNull {
                it.startsWith("$path:") && Sha256.matchesFile(it.substringAfterLast(':'), item.sha256, true)
            } ?: originalKey
        }
    }
    val latest = state.transfers.firstOrNull { it.key == key }
    val label = when {
        item.status != "written" -> "Write failed"
        latest?.error != null -> "Sync failed"
        key in state.confirmed -> latest?.outcome ?: "Confirmed"
        !state.syncEnabled -> "Local"
        else -> "Unconfirmed"
    }
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide details" else "Show details") { open = !open }
        .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.title(), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Text(if (open) "−" else "+", color = MaterialTheme.colorScheme.primary, fontSize = 18.sp)
        }
        Text(item.description(), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium,
                color = if (label.endsWith("failed")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Small(friendlyTime(item.createdAt))
        }
        if (open) {
            item.typeCounts?.takeIf { it.isNotBlank() }?.let { Small(it) }
            Small("${item.summaries} summaries written  ·  " + if (item.verified) "Read back verified" else "Unverified")
            latest?.let { Small("${it.outcome}  ·  ${friendlyTime(it.at)}  ·  ${sizeText(it.bytes)}") }
            latest?.error?.let { Warning(it) }
            androidx.compose.foundation.text.selection.SelectionContainer {
                Column {
                    Small("${item.dirPath}/${item.fileName}")
                    item.sha256?.let {
                        Small("Stored checksum  ·  $it")
                        if (key != originalKey) Small("File SHA-256  ·  ${key.substringAfterLast(':')}")
                    }
                }
            }
        }
    }
}

private fun sizeText(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> "%.1f KiB".format(bytes / 1024.0)
    else -> "%.1f MiB".format(bytes / 1048576.0)
}

private fun parseInstant(iso: String?): Instant? =
    iso?.let { runCatching { Instant.parse(it) }.getOrNull() }

internal fun friendlyTime(iso: String?): String {
    val instant = parseInstant(iso) ?: return "never"
    val zone = ZoneId.systemDefault()
    val dt = instant.atZone(zone)
    val today = LocalDate.now(zone)
    val time = dt.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (dt.toLocalDate()) {
        today -> "Today $time"
        today.minusDays(1) -> "Yesterday $time"
        else -> dt.format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm"))
    }
}

private fun formatCount(n: Int): String = String.format(Locale.getDefault(), "%,d", n)

internal fun cadenceLabel(cadence: ScheduleCadence): String = when (cadence) {
    ScheduleCadence.DAILY -> "Daily"
    ScheduleCadence.WEEKLY -> "Weekly"
    ScheduleCadence.NONE -> "Off"
}

private fun shortName(fileName: String?): String {
    if (fileName.isNullOrBlank()) return "none"
    return fileName.removePrefix("health-connect-").removePrefix("health-connect").trimStart('-')
        .ifBlank { fileName }
}
