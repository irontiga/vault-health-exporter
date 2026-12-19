package com.vaulthealth.exporter.ui

import android.Manifest
import com.vaulthealth.core.sync.Receiver
import com.vaulthealth.core.sync.Transfer
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseRouteResult
import com.vaulthealth.core.model.withConsentedRoute
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vaulthealth.core.daterange.DateRange
import com.vaulthealth.core.model.RouteState
import com.vaulthealth.core.naming.VaultPaths
import com.vaulthealth.core.token.TokenIssue
import com.vaulthealth.core.token.TokenPolicy
import com.vaulthealth.exporter.AppContainer
import com.vaulthealth.exporter.domain.DeltaRun
import com.vaulthealth.exporter.domain.PendingRouteConsent
import com.vaulthealth.exporter.domain.ScheduleCadence
import com.vaulthealth.exporter.domain.WriteOutcome
import com.vaulthealth.exporter.hc.HealthPermissions
import com.vaulthealth.exporter.hc.RecordMapper
import com.vaulthealth.exporter.hc.SdkAvailability
import com.vaulthealth.exporter.storage.VaultPrefsState
import com.vaulthealth.exporter.storage.db.ExportRecordEntity
import com.vaulthealth.exporter.work.WorkScheduler
import com.vaulthealth.exporter.watch.WatcherService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class UiState(
    val availability: SdkAvailability = SdkAvailability.NOT_SUPPORTED,
    val vaultName: String? = null,
    val vaultWritable: Boolean = false,
    val cadence: ScheduleCadence = ScheduleCadence.NONE,
    val watcherSeconds: Int = 0,
    val summariesEnabled: Boolean = true,
    val routesEnabled: Boolean = true,
    val selectedTypes: Set<String> = emptySet(),
    val allTypes: List<String> = emptyList(),
    val enabledTypeCount: Int = 0,
    val grantedCount: Int = 0,
    val totalCount: Int = 0,
    val missingTypes: List<String> = emptyList(),
    val historyGranted: Boolean = false,
    val backgroundGranted: Boolean = false,
    val routesGranted: Boolean = false,
    val changeTokenPresent: Boolean = false,
    val tokenWarning: String? = null,
    val lastSnapshotAt: String? = null,
    val lastSnapshotFile: String? = null,
    val lastSnapshotRecords: Int? = null,
    val lastDeltaAt: String? = null,
    val lastDeltaFile: String? = null,
    val lastDeltaRecords: Int? = null,
    val lastRouteAt: String? = null,
    val lastRouteCount: Int? = null,
    val lastWatchAt: String? = null,
    val lastWatchMessage: String? = null,
    val syncEnabled: Boolean = false,
    val syncUrl: String = "",
    val syncToken: String = "",
    val lastUploadAt: String? = null,
    val lastUploadMessage: String? = null,
    val lastUploadOk: Boolean = false,
    val syncing: Boolean = false,
    val transfers: List<Transfer> = emptyList(),
    val lastSent: Transfer? = null,
    val confirmed: Set<String> = emptySet(),
    val pendingRoutes: List<PendingRouteConsent> = emptyList(),
    val history: List<ExportRecordEntity> = emptyList(),
    val status: String = "",
    val busy: Boolean = false,
)

private data class Flags(
    val activityRecognition: Boolean,
    val vaultWritable: Boolean,
    val candidates: List<PendingRouteConsent>,
)

private data class LocalState(
    val status: String,
    val busy: Boolean,
    val availability: SdkAvailability,
    val granted: Set<String>,
    val flags: Flags,
    val syncing: Boolean,
)

class MainViewModel(
    private val app: Application,
    private val container: AppContainer,
) : ViewModel() {

    private val status = MutableStateFlow("")
    private val busy = MutableStateFlow(false)
    private val exporting = java.util.concurrent.atomic.AtomicBoolean(false)
    private val availability = MutableStateFlow(SdkAvailability.NOT_SUPPORTED)
    private val granted = MutableStateFlow<Set<String>>(emptySet())
    private val activityRecognition = MutableStateFlow(false)
    private val vaultWritable = MutableStateFlow(false)
    private val candidates = MutableStateFlow<List<PendingRouteConsent>>(emptyList())
    private val completed = mutableSetOf<String>()
    private val syncing = container.uploader.active

    private val flags = combine(activityRecognition, vaultWritable, candidates) {
            activity, writable, routeSession ->
        Flags(activity, writable, routeSession)
    }

    private val local = combine(status, busy, availability, granted, flags) {
            statusText, isBusy, sdk, grants, flagState ->
        LocalState(statusText, isBusy, sdk, grants, flagState, false)
    }.combine(syncing) { base, isSyncing ->
        base.copy(syncing = isSyncing)
    }

    val state: StateFlow<UiState> = combine(container.prefs.state, container.history.observeAll(), local) {
            prefs, history, mine ->
        buildState(prefs, history, mine)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    init {
        availability.value = container.gateway.availability()
        // Restart the watcher if it was left on (it may have been killed by the system).
        viewModelScope.launch {
            if (container.prefs.snapshot().watcherSeconds > 0) {
                runCatching { WatcherService.start(app) }
            }
        }
    }

    fun refreshPermissions() {
        viewModelScope.launch {
            availability.value = container.gateway.availability()
            activityRecognition.value = ContextCompat.checkSelfPermission(
                app,
                Manifest.permission.ACTIVITY_RECOGNITION,
            ) == PackageManager.PERMISSION_GRANTED

            val client = container.gateway.clientOrNull()
            val healthGrants = if (client == null) {
                emptySet()
            } else {
                try {
                    client.permissionController.getGrantedPermissions()
                } catch (t: Throwable) {
                    emptySet()
                }
            }
            // READ_EXERCISE_ROUTES is newer than connect-client 1.1.0 and may not be reported by
            // permissionController, so check the platform permission directly as well.
            val routeGrant = if (ContextCompat.checkSelfPermission(app, HealthPermissions.READ_EXERCISE_ROUTES) ==
                PackageManager.PERMISSION_GRANTED
            ) setOf(HealthPermissions.READ_EXERCISE_ROUTES) else emptySet()
            granted.value = healthGrants + routeGrant

            val raw = container.prefs.snapshot().treeUri
            vaultWritable.value = raw != null && withContext(Dispatchers.IO) {
                container.writer.canWrite(Uri.parse(raw))
            }

            refreshRoutes()
        }
    }

    private suspend fun refreshRoutes() {
        val settings = container.prefs.snapshot()
        if (!settings.routesEnabled || !exerciseSelected(settings)) {
            candidates.value = emptyList()
            return
        }
        val found = withContext(Dispatchers.IO) {
            runCatching {
                val end = Instant.now()
                container.gateway.readAll(ExerciseSessionRecord::class, end.minus(365, ChronoUnit.DAYS), end)
                    .filter { it.exerciseRouteResult is ExerciseRouteResult.ConsentRequired }
                    .sortedByDescending { it.startTime }
                    .map {
                        val label = it.title?.takeIf(String::isNotBlank)
                            ?: ExerciseSessionRecord.EXERCISE_TYPE_INT_TO_STRING_MAP[it.exerciseType]
                            ?: "Workout"
                        PendingRouteConsent(it.metadata.id, "$label · ${it.metadata.dataOrigin.packageName}", it.startTime.toString())
                    }
            }.getOrNull()
        }
        if (found == null && settings.treeUri != null) {
            status.value = "Could not check GPS routes. Check exercise access and refresh."
        }
        candidates.value = found.orEmpty().filterNot { it.sessionId in completed }
    }

    private fun exerciseSelected(prefs: VaultPrefsState) =
        prefs.selectedTypes.isEmpty() || "ExerciseSession" in prefs.selectedTypes

    fun onFolderSelected(uri: Uri) {
        viewModelScope.launch {
            completed.clear()
            container.prefs.setVaultUri(uri.toString())
            val failures = withContext(Dispatchers.IO) {
                container.writer.ensureDirectories(
                    uri,
                    listOf(VaultPaths.SNAPSHOTS, VaultPaths.DELTAS, VaultPaths.SUMMARIES),
                )
            }
            vaultWritable.value = withContext(Dispatchers.IO) { container.writer.canWrite(uri) }
            status.value = if (failures.isEmpty()) {
                "Vault folders ready."
            } else {
                "Could not create folders: ${failures.joinToString()}"
            }
        }
    }

    fun onPermissionsResult(result: Set<String>) {
        granted.value = result
        refreshPermissions()
        status.value = "${result.size} Health Connect permissions granted"
    }

    /**
     * Foreground watcher interval in seconds (0 = off). Health Connect offers no push API, so
     * near-immediate export is a short poll; a foreground service is the only way to run one
     * faster than WorkManager's 15-minute floor.
     */
    fun setWatcher(seconds: Int) {
        viewModelScope.launch {
            container.prefs.setWatcherSeconds(seconds)
            runCatching {
                if (seconds > 0) WatcherService.start(app) else WatcherService.stop(app)
            }
            status.value = if (seconds > 0) {
                "Watcher on: checks every ${seconds}s"
            } else {
                "Watcher off"
            }
        }
    }

    /** Cold re-read of the last snapshot and delta, compared to their `.sha256` siblings. */
    fun verifyExports() {
        viewModelScope.launch {
            val uri = vaultUriOrReport() ?: return@launch
            busy.value = true
            try {
                val prefs = container.prefs.snapshot()
                val targets = listOf(
                    VaultPaths.SNAPSHOTS to prefs.lastSnapshotFile,
                    VaultPaths.DELTAS to prefs.lastDeltaFile,
                ).filter { it.second != null }

                if (targets.isEmpty()) {
                    status.value = "Nothing to verify yet"
                    return@launch
                }

                val results = withContext(Dispatchers.IO) {
                    targets.map { (dir, file) ->
                        val checksum = container.writer.readText(uri, dir, "$file.sha256")
                        val expected = checksum?.trim()?.split(Regex("\\s+"))?.firstOrNull()
                        container.writer.verify(uri, dir, file!!, expected)
                    }
                }
                val ok = results.count { it.ok }
                status.value = if (ok == results.size) {
                    "Checksums verified: $ok/${results.size}"
                } else {
                    "Checksum mismatch: " + results.filterNot { it.ok }
                        .joinToString(", ") { "${it.fileName} (${it.detail})" }
                }
            } catch (t: Throwable) {
                status.value = "Verify failed: ${describeError(t)}"
            } finally {
                busy.value = false
            }
        }
    }

    fun setSummaries(enabled: Boolean) {
        viewModelScope.launch {
            container.prefs.setSummariesEnabled(enabled)
            status.value = if (enabled) "Summaries on" else "Summaries off"
        }
    }

    fun setRoutes(enabled: Boolean) {
        viewModelScope.launch {
            container.prefs.setRoutesEnabled(enabled)
            refreshRoutes()
            status.value = if (enabled) "GPS routes on" else "GPS routes off"
        }
    }

    /** Toggles one record type. Changing the set invalidates the change token. */
    fun toggleType(wireName: String) {
        viewModelScope.launch {
            val all = allTypeNames()
            val current = container.prefs.snapshot().selectedTypes.ifEmpty { all }
            val next = if (wireName in current) current - wireName else current + wireName
            applySelection(next, all)
        }
    }

    fun setAllTypes() {
        viewModelScope.launch { applySelection(allTypeNames(), allTypeNames()) }
    }

    private suspend fun applySelection(next: Set<String>, all: Set<String>) {
        if (next.isEmpty()) {
            status.value = "Keep at least one record type selected"
            return
        }
        val normalized = if (next.size >= all.size) emptySet() else next
        if (normalized == container.prefs.snapshot().selectedTypes) return
        container.prefs.setSelectedTypes(normalized)
        // A change token is scoped to the record types it was created for.
        container.prefs.setChangeToken(null)
        container.prefs.setTokenError(com.vaulthealth.core.token.TokenErrorKind.NONE)
        refreshRoutes()
        status.value = if (normalized.isEmpty()) {
            "Exporting all types. Run a snapshot to reseed the change token."
        } else {
            "Exporting ${normalized.size}/${all.size} types. Run a snapshot to reseed the change token."
        }
    }

    private fun allTypeNames(): Set<String> =
        HealthPermissions.recordKClasses.map { it.first.wireName }.toSet()

    fun setSyncEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.prefs.setSyncEnabled(enabled)
            status.value = if (enabled) "Server sync on" else "Server sync off"
        }
    }

    fun saveSyncAndSync(url: String, token: String) {
        viewModelScope.launch {
            val base = url.trim().trimEnd('/')
            if (!Receiver.validBase(base) || !Receiver.validToken(token.trim())) {
                status.value = "Use an HTTPS base address and a token without spaces"
                return@launch
            }
            container.prefs.configureSync(base, token.trim())
            status.value = runUpload(recheck = true)?.message ?: "Server sync is off"
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            status.value = runUpload(recheck = true)?.message ?: "Server sync is off"
        }
    }

    private suspend fun runUpload(recheck: Boolean = false): com.vaulthealth.exporter.sync.VaultUploader.Result? {
        if (!container.prefs.snapshot().syncEnabled) return null
        return container.uploader.syncPending(recheck)
    }

    fun setCadence(cadence: ScheduleCadence) {
        viewModelScope.launch {
            container.prefs.setCadence(cadence)
            WorkScheduler.apply(app, cadence)
            status.value = when (cadence) {
                ScheduleCadence.NONE -> "Scheduled export disabled"
                ScheduleCadence.DAILY -> "Scheduled export enabled: daily"
                ScheduleCadence.WEEKLY -> "Scheduled export enabled: weekly"
            }
        }
    }

    fun runSnapshot(startDay: LocalDate, endDay: LocalDate) {
        viewModelScope.launch {
            if (!exporting.compareAndSet(false, true)) {
                status.value = "An export is already running"
                return@launch
            }
            try {
                if (endDay.isBefore(startDay)) {
                    status.value = "End date must not be before start date"
                    return@launch
                }
                val uri = vaultUriOrReport() ?: return@launch
                busy.value = true
                val zone = ZoneId.systemDefault()
                val range = DateRange.ofLocalDates(startDay, endDay, zone)
                val result = withContext(Dispatchers.IO) {
                    container.snapshotEngine.run(
                        treeUri = uri,
                        range = range,
                        zone = zone,
                        allowRoutes = true,
                    ) { progress -> status.value = progress }
                }
                status.value = result.message + checksumNote(result.outcomes)
                runUpload()
            } catch (t: Throwable) {
                status.value = "Snapshot failed: ${describeError(t)}"
            } finally {
                busy.value = false
                exporting.set(false)
                refreshPermissions()
            }
        }
    }

    fun exportNow() {
        viewModelScope.launch {
            if (!exporting.compareAndSet(false, true)) {
                status.value = "An export is already running"
                return@launch
            }
            val uri = vaultUriOrReport() ?: run { exporting.set(false); return@launch }
            status.value = "Checking Health Connect…"
            busy.value = true
            try {
                val run = withContext(Dispatchers.IO) {
                    container.deltaEngine.run(uri, ZoneId.systemDefault(), allowRoutes = false) { status.value = it }
                }
                status.value = when (run) {
                    is DeltaRun.Completed ->
                        "Delta ${run.fileName}: ${run.upserts} upserts, ${run.deletions} deletions, ${run.summaries} summaries"

                    DeltaRun.NoChanges -> "No new Health Connect changes"
                    is DeltaRun.NeedsSnapshot -> run.prompt
                    is DeltaRun.Failed -> "Export failed: ${run.reason}"
                }
                if (run is DeltaRun.Completed || run == DeltaRun.NoChanges) runUpload()
            } catch (t: Throwable) {
                status.value = "Export failed: ${describeError(t)}"
            } finally {
                exporting.set(false)
                busy.value = false
            }
        }
    }

    /**
     * Bulk route import, used once READ_EXERCISE_ROUTES is granted. Reads every exercise session
     * in the last year and exports all routes that are now readable.
     */
    fun importAllRoutes() {
        viewModelScope.launch {
            val uri = vaultUriOrReport() ?: return@launch
            busy.value = true
            try {
                val end = Instant.now()
                val start = end.minus(365, ChronoUnit.DAYS)
                val withRoutes = withContext(Dispatchers.IO) {
                    container.gateway.readAll(ExerciseSessionRecord::class, start, end)
                        .mapNotNull { RecordMapper.map(it, allowRoutes = true) }
                        .filter {
                            val route = it.route
                            route != null && route.state == RouteState.AVAILABLE && route.points.isNotEmpty()
                        }
                }
                if (withRoutes.isEmpty()) {
                    status.value = "No readable routes. Check individual GPS requests or Health Connect access."
                    return@launch
                }
                val run = withContext(Dispatchers.IO) {
                    container.deltaEngine.writeRoutePatch(uri, withRoutes)
                }
                when (run) {
                    is DeltaRun.Completed -> {
                        refreshRoutes()
                        status.value = "${withRoutes.size} routes exported (${run.fileName})"
                        runUpload()
                    }

                    DeltaRun.NoChanges -> status.value = "Routes unchanged; nothing written"
                    else -> status.value = "Route export failed"
                }
            } catch (t: Throwable) {
                status.value = "Route export failed: ${describeError(t)}"
            } finally {
                busy.value = false
            }
        }
    }

    fun onRouteDialogUnavailable() {
        status.value = "Route sharing unavailable. Update Health Connect or check exercise access."
    }

    fun onRouteResult(id: String?, route: ExerciseRoute?) {
        if (id == null || route == null || route.route.isEmpty()) {
            status.value = "No GPS route shared. Nothing was exported."
            return
        }
        viewModelScope.launch {
            val settings = container.prefs.snapshot()
            val uri = vaultUriOrReport() ?: return@launch
            if (!settings.routesEnabled || !exerciseSelected(settings)) {
                status.value = "Enable GPS and exercise sessions before exporting a route."
                return@launch
            }
            busy.value = true
            try {
                val run = withContext(Dispatchers.IO) {
                    val session = container.gateway.readOne(ExerciseSessionRecord::class, id)
                    val record = session?.let { RecordMapper.map(it, allowRoutes = false) }
                        ?.withConsentedRoute(id, RecordMapper.routeFromConsent(route))
                        ?: return@withContext DeltaRun.Failed("Could not match the shared route to the selected workout")
                    container.deltaEngine.writeRoutePatch(uri, listOf(record))
                }
                if (run is DeltaRun.Completed || run == DeltaRun.NoChanges) {
                    completed.add(id)
                    candidates.value = candidates.value.filterNot { it.sessionId == id }
                    container.prefs.setPendingRoutes(settings.pendingRoutes.filterNot { it.sessionId == id })
                    status.value = if (run is DeltaRun.Completed) "Saved one route · ${route.route.size} GPS points"
                        else "That route is already saved"
                    runUpload()
                } else {
                    status.value = (run as? DeltaRun.Failed)?.reason ?: "Route export failed"
                }
            } catch (e: Exception) {
                status.value = "Route export failed: ${describeError(e)}"
            } finally {
                busy.value = false
            }
        }
    }

    /** Reads the folder directly from private storage rather than a possibly-uncollected flow. */
    private suspend fun vaultUriOrReport(): Uri? {
        val raw = container.prefs.snapshot().treeUri
        if (raw == null) {
            status.value = "Select your vault folder first"
            return null
        }
        return Uri.parse(raw)
    }

    private fun buildState(
        prefs: VaultPrefsState,
        history: List<ExportRecordEntity>,
        mine: LocalState,
    ): UiState {
        val granted = HealthPermissions.slots.count { it.permission in mine.granted }
        val missing = HealthPermissions.slots
            .filter { it.permission !in mine.granted && (prefs.selectedTypes.isEmpty() || it.recordType.wireName in prefs.selectedTypes) }
            .map { it.recordType.wireName }
        val allTypes = HealthPermissions.recordKClasses.map { it.first.wireName }
        val latestSnapshot = history.firstOrNull { it.kind == "snapshot" && it.status == "written" }
        val latestDelta = history.firstOrNull { it.kind == "delta" && it.status == "written" }
        val latestRoute = history.firstOrNull { it.kind == "route" && it.status == "written" }
        return UiState(
            availability = mine.availability,
            vaultName = prefs.treeUri?.let { uri ->
                runCatching { Uri.decode(uri).substringAfterLast('/') }.getOrNull()
            },
            vaultWritable = mine.flags.vaultWritable,
            cadence = prefs.cadence,
            watcherSeconds = prefs.watcherSeconds,
            summariesEnabled = prefs.summariesEnabled,
            routesEnabled = prefs.routesEnabled,
            selectedTypes = prefs.selectedTypes,
            allTypes = allTypes,
            enabledTypeCount = if (prefs.selectedTypes.isEmpty()) allTypes.size else prefs.selectedTypes.size,
            grantedCount = granted,
            totalCount = HealthPermissions.slots.size,
            missingTypes = missing,
            historyGranted = HealthPermissions.READ_HISTORY in mine.granted,
            backgroundGranted = HealthPermissions.READ_BACKGROUND in mine.granted,
            routesGranted = HealthPermissions.READ_EXERCISE_ROUTES in mine.granted,
            changeTokenPresent = !prefs.changeToken.isNullOrBlank(),
            tokenWarning = TokenPolicy.promptFor(TokenPolicy.issueFor(prefs.tokenError))
                ?: if (prefs.changeToken.isNullOrBlank()) {
                    TokenPolicy.promptFor(TokenIssue.MISSING)
                } else {
                    null
                },
            lastSnapshotAt = prefs.lastSnapshotAt ?: latestSnapshot?.createdAt,
            lastSnapshotFile = prefs.lastSnapshotFile ?: latestSnapshot?.fileName,
            lastSnapshotRecords = prefs.lastSnapshotRecords ?: latestSnapshot?.recordCount,
            lastDeltaAt = prefs.lastDeltaAt ?: latestDelta?.createdAt,
            lastDeltaFile = prefs.lastDeltaFile ?: latestDelta?.fileName,
            lastDeltaRecords = prefs.lastDeltaRecords ?: latestDelta?.let { it.upserts + it.deletions },
            lastRouteAt = prefs.lastRouteAt ?: latestRoute?.createdAt,
            lastRouteCount = prefs.lastRouteCount ?: latestRoute?.recordCount,
            lastWatchAt = prefs.lastWatchAt,
            lastWatchMessage = prefs.lastWatchMessage,
            syncEnabled = prefs.syncEnabled,
            syncUrl = prefs.syncUrl ?: "",
            syncToken = prefs.syncToken ?: "",
            lastUploadAt = prefs.lastUploadAt,
            lastUploadMessage = prefs.lastUploadMessage,
            lastUploadOk = prefs.lastUploadOk,
            syncing = mine.syncing,
            pendingRoutes = if (prefs.routesEnabled && exerciseSelected(prefs)) mine.flags.candidates else emptyList(),
            history = history,
            transfers = prefs.transfers,
            lastSent = prefs.lastSent,
            confirmed = prefs.uploadedFiles,
            status = mine.status,
            busy = mine.busy,
        )
    }

    private fun describeError(t: Throwable): String {
        val message = t.message ?: t::class.java.simpleName
        val looksLikePermission = message.contains("permission", ignoreCase = true) ||
            message.contains("SecurityException", ignoreCase = true)
        return if (looksLikePermission) {
            "Health Connect access is missing. Tap \"Permissions\" above and grant read access, " +
                "then try again. ($message)"
        } else {
            message
        }
    }

    private fun checksumNote(outcomes: List<WriteOutcome>): String {
        val written = outcomes.filterIsInstance<WriteOutcome.Written>()
        if (written.isEmpty()) return ""
        val verified = written.count { it.verified }
        return " • checksums verified for $verified/${written.size} files"
    }

    companion object {
        fun factory(app: Application, container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    MainViewModel(app, container) as T
            }
    }
}
