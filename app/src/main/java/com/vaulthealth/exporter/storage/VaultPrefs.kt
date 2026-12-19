package com.vaulthealth.exporter.storage

import android.content.Context
import com.vaulthealth.core.sync.Transfer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vaulthealth.core.model.VheJson
import com.vaulthealth.core.token.TokenErrorKind
import com.vaulthealth.exporter.domain.PendingRouteConsent
import com.vaulthealth.exporter.domain.ScheduleCadence
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "vault_prefs")

data class VaultPrefsState(
    val treeUri: String?,
    val cadence: ScheduleCadence,
    /** Foreground watcher poll interval in seconds; 0 means the watcher is off. */
    val watcherSeconds: Int,
    /** Write daily Markdown summaries. */
    val summariesEnabled: Boolean,
    /** Export exercise GPS routes (foreground only). */
    val routesEnabled: Boolean,
    /** Record types to export by wire name; empty means every supported type. */
    val selectedTypes: Set<String>,
    val changeToken: String?,
    val tokenError: TokenErrorKind,
    val lastSnapshotAt: String?,
    val lastSnapshotFile: String?,
    val lastSnapshotRecords: Int?,
    val lastDeltaAt: String?,
    val lastDeltaFile: String?,
    val lastDeltaRecords: Int?,
    val lastRouteAt: String?,
    val lastRouteCount: Int?,
    val lastWatchAt: String?,
    val lastWatchMessage: String?,
    val syncEnabled: Boolean,
    val syncUrl: String?,
    val syncToken: String?,
    val transfers: List<Transfer>,
    val lastSent: Transfer?,
    val uploadedFiles: Set<String>,
    val lastUploadAt: String?,
    val lastUploadMessage: String?,
    val lastUploadOk: Boolean,
    val pendingRoutes: List<PendingRouteConsent>,
    val lastMessage: String?,
)

/**
 * All private state lives here: the chosen vault tree URI, schedule, change token and
 * the pending route-consent prompts. Never exported, never backed up.
 */
class VaultPrefs(private val context: Context) {

    private object Keys {
        val VAULT_URI = stringPreferencesKey("vault_tree_uri")
        val SCHEDULE = stringPreferencesKey("schedule_cadence")
        val WATCHER_SECONDS = intPreferencesKey("watcher_seconds")
        val SUMMARIES = booleanPreferencesKey("summaries_enabled")
        val ROUTES = booleanPreferencesKey("routes_enabled")
        val SELECTED_TYPES = stringSetPreferencesKey("selected_types")
        val CHANGE_TOKEN = stringPreferencesKey("change_token")
        val TOKEN_ERROR = stringPreferencesKey("token_error")
        val LAST_SNAPSHOT_AT = stringPreferencesKey("last_snapshot_at")
        val LAST_SNAPSHOT_FILE = stringPreferencesKey("last_snapshot_file")
        val LAST_SNAPSHOT_RECORDS = intPreferencesKey("last_snapshot_records")
        val LAST_DELTA_AT = stringPreferencesKey("last_delta_at")
        val LAST_DELTA_FILE = stringPreferencesKey("last_delta_file")
        val LAST_DELTA_RECORDS = intPreferencesKey("last_delta_records")
        val LAST_ROUTE_AT = stringPreferencesKey("last_route_at")
        val LAST_ROUTE_COUNT = intPreferencesKey("last_route_count")
        val LAST_WATCH_AT = stringPreferencesKey("last_watch_at")
        val LAST_WATCH_MESSAGE = stringPreferencesKey("last_watch_message")
        val SYNC_ENABLED = booleanPreferencesKey("server_sync_enabled")
        val SYNC_URL = stringPreferencesKey("server_sync_url")
        val SYNC_TOKEN = stringPreferencesKey("server_sync_token")
        val TRANSFERS = stringPreferencesKey("transfer_history")
        val LAST_SENT = stringPreferencesKey("last_sent")
        val UPLOADED_FILES = stringSetPreferencesKey("uploaded_files")
        val LAST_UPLOAD_AT = stringPreferencesKey("last_upload_at")
        val LAST_UPLOAD_MESSAGE = stringPreferencesKey("last_upload_message")
        val LAST_UPLOAD_OK = booleanPreferencesKey("last_upload_ok")
        val PENDING_ROUTES = stringPreferencesKey("pending_route_consent")
        val LAST_MESSAGE = stringPreferencesKey("last_message")
    }

    val state: Flow<VaultPrefsState> = context.dataStore.data.map { prefs ->
        VaultPrefsState(
            treeUri = prefs[Keys.VAULT_URI],
            cadence = prefs[Keys.SCHEDULE]?.let { runCatching { ScheduleCadence.valueOf(it) }.getOrNull() }
                ?: ScheduleCadence.NONE,
            watcherSeconds = prefs[Keys.WATCHER_SECONDS] ?: 0,
            summariesEnabled = prefs[Keys.SUMMARIES] ?: true,
            routesEnabled = prefs[Keys.ROUTES] ?: true,
            selectedTypes = prefs[Keys.SELECTED_TYPES] ?: emptySet(),
            changeToken = prefs[Keys.CHANGE_TOKEN],
            tokenError = prefs[Keys.TOKEN_ERROR]?.let { runCatching { TokenErrorKind.valueOf(it) }.getOrNull() }
                ?: TokenErrorKind.NONE,
            lastSnapshotAt = prefs[Keys.LAST_SNAPSHOT_AT],
            lastSnapshotFile = prefs[Keys.LAST_SNAPSHOT_FILE],
            lastSnapshotRecords = prefs[Keys.LAST_SNAPSHOT_RECORDS],
            lastDeltaAt = prefs[Keys.LAST_DELTA_AT],
            lastDeltaFile = prefs[Keys.LAST_DELTA_FILE],
            lastDeltaRecords = prefs[Keys.LAST_DELTA_RECORDS],
            lastRouteAt = prefs[Keys.LAST_ROUTE_AT],
            lastRouteCount = prefs[Keys.LAST_ROUTE_COUNT],
            lastWatchAt = prefs[Keys.LAST_WATCH_AT],
            lastWatchMessage = prefs[Keys.LAST_WATCH_MESSAGE],
            syncEnabled = prefs[Keys.SYNC_ENABLED] ?: false,
            syncUrl = prefs[Keys.SYNC_URL],
            syncToken = prefs[Keys.SYNC_TOKEN],
            transfers = prefs[Keys.TRANSFERS]?.let { decodeTransfers(it) }.orEmpty(),
            lastSent = prefs[Keys.LAST_SENT]?.let { decodeTransfers(it).firstOrNull() },
            uploadedFiles = prefs[Keys.UPLOADED_FILES] ?: emptySet(),
            lastUploadAt = prefs[Keys.LAST_UPLOAD_AT],
            lastUploadMessage = prefs[Keys.LAST_UPLOAD_MESSAGE],
            lastUploadOk = prefs[Keys.LAST_UPLOAD_OK] ?: false,
            pendingRoutes = prefs[Keys.PENDING_ROUTES]?.let(::decodeRoutes) ?: emptyList(),
            lastMessage = prefs[Keys.LAST_MESSAGE],
        )
    }

    suspend fun snapshot(): VaultPrefsState = state.first()

    suspend fun setVaultUri(uri: String) = context.dataStore.edit { it[Keys.VAULT_URI] = uri }

    suspend fun setCadence(cadence: ScheduleCadence) =
        context.dataStore.edit { it[Keys.SCHEDULE] = cadence.name }

    suspend fun setWatcherSeconds(seconds: Int) =
        context.dataStore.edit { it[Keys.WATCHER_SECONDS] = seconds }

    suspend fun setSummariesEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.SUMMARIES] = enabled }

    suspend fun setRoutesEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.ROUTES] = enabled }

    suspend fun setSelectedTypes(types: Set<String>) =
        context.dataStore.edit { it[Keys.SELECTED_TYPES] = types }

    suspend fun setChangeToken(token: String?) = context.dataStore.edit { prefs ->
        if (token == null) prefs.remove(Keys.CHANGE_TOKEN) else prefs[Keys.CHANGE_TOKEN] = token
    }

    suspend fun setTokenError(kind: TokenErrorKind) =
        context.dataStore.edit { it[Keys.TOKEN_ERROR] = kind.name }

    suspend fun recordSnapshot(at: String, fileName: String, records: Int) = context.dataStore.edit {
        it[Keys.LAST_SNAPSHOT_AT] = at
        it[Keys.LAST_SNAPSHOT_FILE] = fileName
        it[Keys.LAST_SNAPSHOT_RECORDS] = records
    }

    suspend fun recordDelta(at: String, fileName: String, records: Int) = context.dataStore.edit {
        it[Keys.LAST_DELTA_AT] = at
        it[Keys.LAST_DELTA_FILE] = fileName
        it[Keys.LAST_DELTA_RECORDS] = records
    }

    suspend fun recordRoute(at: String, count: Int) = context.dataStore.edit {
        it[Keys.LAST_ROUTE_AT] = at
        it[Keys.LAST_ROUTE_COUNT] = count
    }

    suspend fun recordWatchCheck(at: String, message: String) = context.dataStore.edit {
        it[Keys.LAST_WATCH_AT] = at
        it[Keys.LAST_WATCH_MESSAGE] = message
    }

    suspend fun setSyncEnabled(enabled: Boolean) =
        context.dataStore.edit { it[Keys.SYNC_ENABLED] = enabled }

    // Save credentials and reset the receipt cache in the same DataStore transaction.
    suspend fun configureSync(url: String, token: String) = context.dataStore.edit { prefs ->
        if (prefs[Keys.SYNC_URL]?.trimEnd('/') != url || prefs[Keys.SYNC_TOKEN] != token) {
            prefs.remove(Keys.UPLOADED_FILES)
            prefs.remove(Keys.TRANSFERS)
            prefs.remove(Keys.LAST_SENT)
            prefs.remove(Keys.LAST_UPLOAD_AT)
            prefs.remove(Keys.LAST_UPLOAD_MESSAGE)
            prefs.remove(Keys.LAST_UPLOAD_OK)
        }
        prefs[Keys.SYNC_URL] = url
        prefs[Keys.SYNC_TOKEN] = token
        prefs[Keys.SYNC_ENABLED] = true
    }

    private fun decodeTransfers(raw: String): List<Transfer> =
        runCatching { VheJson.codec.decodeFromString<List<Transfer>>(raw) }.getOrDefault(emptyList())

    private fun Preferences.sameServer(state: VaultPrefsState) =
        this[Keys.SYNC_URL] == state.syncUrl && this[Keys.SYNC_TOKEN] == state.syncToken

    suspend fun recordTransfer(state: VaultPrefsState, event: Transfer) = context.dataStore.edit { prefs ->
        if (!prefs.sameServer(state)) return@edit
        val keys = prefs[Keys.UPLOADED_FILES].orEmpty()
        prefs[Keys.UPLOADED_FILES] = if (event.error == null) keys + event.key else keys - event.key
        val recent = prefs[Keys.TRANSFERS]?.let { decodeTransfers(it) }.orEmpty()
        prefs[Keys.TRANSFERS] = VheJson.codec.encodeToString(listOf(event) + recent.take(49))
        if (event.outcome == "Uploaded") {
            prefs[Keys.LAST_SENT] = VheJson.codec.encodeToString(listOf(event))
        }
    }

    suspend fun setLastUploadResult(state: VaultPrefsState, at: String, message: String, ok: Boolean) =
        context.dataStore.edit {
            if (!it.sameServer(state)) return@edit
            it[Keys.LAST_UPLOAD_AT] = at
            it[Keys.LAST_UPLOAD_MESSAGE] = message
            it[Keys.LAST_UPLOAD_OK] = ok
        }

    suspend fun setLastMessage(message: String) =
        context.dataStore.edit { it[Keys.LAST_MESSAGE] = message }

    suspend fun setPendingRoutes(routes: List<PendingRouteConsent>) = context.dataStore.edit {
        it[Keys.PENDING_ROUTES] = encodeRoutes(routes)
    }

    private fun encodeRoutes(routes: List<PendingRouteConsent>): String =
        VheJson.codec.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(PendingRouteConsent.serializer()),
            routes,
        )

    private fun decodeRoutes(raw: String): List<PendingRouteConsent> = runCatching {
        VheJson.codec.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(PendingRouteConsent.serializer()),
            raw,
        )
    }.getOrDefault(emptyList())
}
