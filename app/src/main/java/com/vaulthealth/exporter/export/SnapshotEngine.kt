package com.vaulthealth.exporter.export

import android.net.Uri
import com.vaulthealth.core.checksum.Sha256
import com.vaulthealth.core.daterange.DateRange
import com.vaulthealth.core.model.HealthRecord
import com.vaulthealth.core.model.NdjsonSchema
import com.vaulthealth.core.model.RecordType
import com.vaulthealth.core.model.RouteState
import com.vaulthealth.core.naming.FileNames
import com.vaulthealth.core.naming.VaultPaths
import com.vaulthealth.core.ndjson.AppInfo
import com.vaulthealth.core.ndjson.Checksum
import com.vaulthealth.core.ndjson.ExportHeader
import com.vaulthealth.core.ndjson.ExportKind
import com.vaulthealth.core.ndjson.ExportManifest
import com.vaulthealth.core.ndjson.ManifestBuilder
import com.vaulthealth.core.ndjson.NdjsonCodec
import com.vaulthealth.core.summary.SummaryAggregator
import com.vaulthealth.core.token.TokenErrorKind
import com.vaulthealth.exporter.BuildConfig
import com.vaulthealth.exporter.domain.ExportRunResult
import com.vaulthealth.exporter.domain.PendingRouteConsent
import com.vaulthealth.exporter.domain.WriteOutcome
import com.vaulthealth.exporter.hc.HealthConnectGateway
import com.vaulthealth.exporter.hc.HealthPermissions
import com.vaulthealth.exporter.hc.RecordMapper
import com.vaulthealth.exporter.storage.VaultPrefs
import com.vaulthealth.exporter.storage.VaultWriter
import com.vaulthealth.exporter.storage.db.ExportHistoryDao
import com.vaulthealth.exporter.storage.db.ExportRecordEntity
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One-time historical snapshot: reads a date range, writes a single immutable NDJSON file,
 * a sibling `.sha256`, then seeds the change token so incremental deltas can follow.
 *
 * Records are streamed straight to disk and hashed as they go, so an "All time" export never
 * has to hold the whole history in memory. Duplicate records are dropped with a 64-bit
 * fingerprint set rather than keeping the records themselves.
 */
class SnapshotEngine(
    private val gateway: HealthConnectGateway,
    private val prefs: VaultPrefs,
    private val writer: VaultWriter,
    private val history: ExportHistoryDao,
    private val summaries: SummaryEngine,
) {
    suspend fun run(
        treeUri: Uri,
        range: DateRange,
        zone: ZoneId,
        allowRoutes: Boolean,
        onProgress: (String) -> Unit,
    ): ExportRunResult {
        val exportedAt = Instant.now()
        val startDay = range.startLocalDate(zone)
        val endDay = range.endLocalDate(zone)

        // Cheap, stable identity for a closed range. Re-running is a no-op only while the
        // previously written file is still present, so deleting a snapshot from the vault lets
        // it be regenerated.
        val contentId = "snap-${startDay}_$endDay"
        val preferences = prefs.snapshot()
        val validToken = !preferences.changeToken.isNullOrBlank() && preferences.tokenError == TokenErrorKind.NONE
        val previous = history.findByContent("snapshot", contentId)
        if (validToken && previous != null && writer.exists(treeUri, VaultPaths.SNAPSHOTS, previous.fileName)) {
            return ExportRunResult(
                kind = "snapshot",
                outcomes = listOf(WriteOutcome.Skipped("(duplicate)", "range already exported")),
                recordTotal = 0,
                message = "That range was already exported; nothing written",
            )
        }

        onProgress("Requesting a change token…")
        val types = HealthPermissions.kClassesFor(preferences.selectedTypes)
        val includeRoutes = allowRoutes && preferences.routesEnabled
        // Taken BEFORE reading so no changes can slip between snapshot and first delta.
        val tokenBefore = gateway.newChangesToken(types.toSet())

        val baseName = FileNames.snapshot(startDay, endDay)
        val fileName = uniqueName(treeUri, VaultPaths.SNAPSHOTS, baseName)
        onProgress("Writing $fileName…")

        val stream = writer.openImmutable(treeUri, VaultPaths.SNAPSHOTS, fileName)
            ?: return ExportRunResult(
                kind = "snapshot",
                outcomes = listOf(WriteOutcome.Failed("could not open $fileName")),
                recordTotal = 0,
                message = "Snapshot failed: could not create $fileName",
            )

        val header = ExportHeader(
            schema = NdjsonSchema.NAME,
            version = NdjsonSchema.VERSION,
            kind = ExportKind.SNAPSHOT,
            exportedAt = exportedAt.toString(),
            requestedRange = range.asRequestedRange(zone),
            changeTokenBefore = tokenBefore,
            app = AppInfo(version = BuildConfig.VERSION_NAME),
        )
        stream.append(NdjsonCodec.encodeHeader(header)).append("\n")

        val seen = HashSet<Long>(1 shl 20)
        val recordCounts = sortedMapOf<String, Int>()
        val issueCounts = sortedMapOf<String, Int>()
        val days = sortedSetOf<LocalDate>()
        val pendingRoutes = mutableListOf<PendingRouteConsent>()
        var total = 0
        var duplicates = 0

        types.forEach { klass ->
            val native = gateway.readAllOrEmpty(klass, range.start, range.end)
            for (record in native) {
                val mapped = RecordMapper.map(record, includeRoutes) ?: continue
                if (!seen.add(fingerprint(mapped.canonicalKey))) {
                    duplicates++
                    continue
                }
                total++
                recordCounts[mapped.type.wireName] = (recordCounts[mapped.type.wireName] ?: 0) + 1
                ManifestBuilder.issueKeysFor(mapped).forEach { key ->
                    issueCounts[key] = (issueCounts[key] ?: 0) + 1
                }
                dayOf(mapped, zone)?.let(days::add)
                if (mapped.type == RecordType.EXERCISE &&
                    mapped.route?.state == RouteState.CONSENT_REQUIRED
                ) {
                    pendingRoutes += PendingRouteConsent(mapped.id, mapped.titleOrId(), mapped.startTime)
                }
                stream.append(NdjsonCodec.encodeRecord(mapped)).append("\n")
            }
            onProgress("$total records…")
        }

        // The manifest is built from the hash of the payload that was actually persisted.
        val fileOutcome = stream.finishWithManifest { payloadSha ->
            NdjsonCodec.encodeManifest(
                ExportManifest(
                    recordTotal = total,
                    recordCounts = recordCounts,
                    issueCounts = issueCounts,
                    exportedAt = exportedAt.toString(),
                    requestedRange = range.asRequestedRange(zone),
                    changeTokenBefore = tokenBefore,
                    checksum = Checksum(scope = NdjsonCodec.SCOPE_PAYLOAD, value = payloadSha),
                ),
            )
        }
        val outcomes = mutableListOf(fileOutcome)
        if (fileOutcome !is WriteOutcome.Written) {
            history.insert(
                ExportRecordEntity(
                    fileName = fileName,
                    kind = "snapshot",
                    dirPath = VaultPaths.SNAPSHOTS,
                    recordCount = total,
                    upserts = 0,
                    deletions = 0,
                    summaries = 0,
                    sha256 = null,
                    verified = false,
                    createdAt = exportedAt.toString(),
                    status = fileOutcome::class.java.simpleName,
                    contentId = contentId,
                ),
            )
            return ExportRunResult("snapshot", outcomes, total, messageFor(fileOutcome, fileName))
        }

        val sidecar = writer.writeChecksum(treeUri, VaultPaths.SNAPSHOTS, fileName, fileOutcome.sha256)
        outcomes += sidecar
        if (sidecar !is WriteOutcome.Written) {
            return ExportRunResult("snapshot", outcomes, total, "Checksum write failed for $fileName. Retry the snapshot.")
        }
        prefs.setChangeToken(tokenBefore)
        prefs.setTokenError(TokenErrorKind.NONE)
        prefs.recordSnapshot(exportedAt.toString(), fileName, total)
        prefs.setLastMessage("Snapshot $fileName written ($total records)")
        prefs.setPendingRoutes(pendingRoutes)

        val summaryOutcomes = if (preferences.summariesEnabled) {
            onProgress("Writing daily summaries…")
            val summaryDays = days.toList().takeLast(MAX_SUMMARY_DAYS)
            summaries.writeByFetch(treeUri, summaryDays, zone, exportedAt)
        } else {
            emptyList()
        }
        outcomes += summaryOutcomes

        history.insert(
            ExportRecordEntity(
                fileName = fileName,
                kind = "snapshot",
                dirPath = VaultPaths.SNAPSHOTS,
                recordCount = total,
                upserts = 0,
                deletions = 0,
                summaries = summaryOutcomes.count { it is WriteOutcome.Written },
                sha256 = fileOutcome.sha256,
                verified = fileOutcome.verified,
                createdAt = exportedAt.toString(),
                status = "written",
                typeCounts = recordCounts.toSummary(),
                contentId = contentId,
            ),
        )

        val suffix = if (duplicates > 0) " ($duplicates duplicates skipped)" else ""
        return ExportRunResult(
            kind = "snapshot",
            outcomes = outcomes,
            recordTotal = total,
            message = "Wrote $fileName and $fileName.sha256$suffix",
        )
    }

    private fun messageFor(outcome: WriteOutcome, fileName: String): String = when (outcome) {
        is WriteOutcome.Written -> "Wrote $fileName and $fileName.sha256"
        is WriteOutcome.AlreadyExists -> "$fileName already exists"
        is WriteOutcome.Skipped -> "Nothing to export: ${outcome.reason}"
        is WriteOutcome.Failed -> "Snapshot failed: ${outcome.reason}"
    }

    private fun uniqueName(treeUri: Uri, dirPath: String, baseName: String): String {
        if (!writer.exists(treeUri, dirPath, baseName)) return baseName
        val stem = baseName.removeSuffix(".ndjson")
        var index = 2
        while (index < 100) {
            val candidate = "$stem-$index.ndjson"
            if (!writer.exists(treeUri, dirPath, candidate)) return candidate
            index++
        }
        return baseName
    }

    private fun dayOf(record: HealthRecord, zone: ZoneId): LocalDate? {
        val anchor = if (record.type == RecordType.SLEEP && record.endTime != null) {
            record.endTime
        } else {
            record.startTime
        }
        return runCatching { Instant.parse(anchor).atZone(zone).toLocalDate() }.getOrNull()
    }

    /** 64-bit FNV-1a fingerprint of the dedupe key; collisions are negligible at this scale. */
    private fun fingerprint(key: String): Long {
        var hash = -0x340d631b7bdddcdbL
        for (char in key) {
            hash = hash xor char.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash
    }

    private companion object {
        /** Summaries are regenerable; cap them so an all-time export stays bounded. */
        const val MAX_SUMMARY_DAYS = 90
    }
}

private fun HealthRecord.titleOrId(): String =
    (values[SummaryAggregator.KEY_TITLE] as? JsonPrimitive)?.content
        ?: (values[SummaryAggregator.KEY_EXERCISE_TYPE] as? JsonPrimitive)?.content
        ?: "Workout"
