package com.vaulthealth.exporter.sync

import android.net.Uri
import com.vaulthealth.core.checksum.Sha256
import com.vaulthealth.core.naming.VaultPaths
import com.vaulthealth.core.sync.Receiver
import com.vaulthealth.core.sync.Transfer
import com.vaulthealth.exporter.storage.VaultPrefs
import com.vaulthealth.exporter.storage.VaultWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** One queue shared by WorkManager, the watcher and foreground actions. */
class VaultUploader(private val prefs: VaultPrefs, private val writer: VaultWriter) {
    data class Result(val ok: Boolean, val uploaded: Int, val skipped: Int, val failed: Int, val message: String)

    private val lock = Mutex()
    val active = MutableStateFlow(false)

    suspend fun syncPending(recheck: Boolean = false): Result = withContext(Dispatchers.IO) {
        lock.withLock {
            active.value = true
            try {
                sync(recheck)
            } finally {
                active.value = false
            }
        }
    }

    private suspend fun sync(recheck: Boolean): Result {
        val state = prefs.snapshot()
        val base = state.syncUrl.orEmpty().trimEnd('/')
        val token = state.syncToken.orEmpty()
        var sent = 0
        var cached = 0
        var matched = 0
        var failed = 0
        var ignored = 0
        var lastError: String? = null
        suspend fun finish(message: String, ok: Boolean = false): Result {
            prefs.setLastUploadResult(state, Instant.now().toString(), message, ok)
            return Result(ok, sent, cached + matched, failed, message)
        }

        if (!state.syncEnabled) return Result(true, 0, 0, 0, "Server sync is off")
        if (!Receiver.validBase(base) || !Receiver.validToken(token)) {
            return finish("Enter a valid HTTPS address and upload token")
        }
        val tree = state.treeUri?.let(Uri::parse)
        if (tree == null || !writer.canWrite(tree)) return finish("Choose a writable vault folder")

        try {
            outer@ for (dir in listOf(VaultPaths.SNAPSHOTS, VaultPaths.DELTAS)) {
                val names = writer.list(tree, dir).toSet()
                for (name in names.filter { it.endsWith(".ndjson") }.sorted()) {
                    currentCoroutineContext().ensureActive()
                    val current = prefs.snapshot()
                    if (!current.syncEnabled || current.syncUrl != state.syncUrl ||
                        current.syncToken != state.syncToken || current.treeUri != state.treeUri
                    ) return Result(false, sent, cached + matched, failed, "Sync settings changed")

                    // Only immutable exports with a checksum sidecar are eligible.
                    val sidecar = if ("$name.sha256" in names) writer.readText(tree, dir, "$name.sha256") else null
                    if (sidecar.isNullOrBlank()) {
                        ignored++
                        continue
                    }
                    val checksum = Sha256.parseChecksumLine(sidecar)
                    // Avoid re-reading huge immutable files on every watcher tick.
                    if (!recheck && checksum?.fileName == name && "$dir/$name:${checksum.hash}" in state.uploadedFiles) {
                        cached++
                        continue
                    }
                    val info = hashLocal(tree, dir, name)
                    if (info == null) {
                        failed++
                        lastError = "Cannot read $name"
                        continue
                    }
                    val key = "$dir/$name:${info.sha}"
                    if (checksum?.fileName != name || !Sha256.matchesFile(info.sha, checksum.hash, dir == VaultPaths.SNAPSHOTS)) {
                        failed++
                        lastError = "Local checksum mismatch · $name"
                        prefs.recordTransfer(state, Transfer(key, Instant.now().toString(), info.bytes, "Failed", lastError))
                        continue
                    }
                    if (!recheck && key in state.uploadedFiles) {
                        cached++
                        continue
                    }
                    val url = URL("$base/api/v1/file/$dir/${encode(name)}")
                    val outcome = try {
                        if (exists(url, token, info.sha)) {
                            "Matched"
                        } else {
                            upload(url, token, tree, dir, name, info)
                            // A proxy or login page can also return 2xx. Require positive confirmation.
                            if (!exists(url, token, info.sha)) throw Rejected("File missing after upload")
                            "Uploaded"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        val reason = (e as? Rejected)?.message ?: "Connection failed. Check network and TLS"
                        lastError = "$reason · $name"
                        prefs.recordTransfer(state, Transfer(key, Instant.now().toString(), info.bytes, "Failed", reason))
                        if (e is Rejected && e.fileOnly) continue else break@outer
                    }
                    if (outcome == "Uploaded") sent++ else matched++
                    prefs.recordTransfer(state, Transfer(key, Instant.now().toString(), info.bytes, outcome))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed++
            lastError = "Could not scan the vault or save sync progress"
        }
        val message = listOfNotNull(
            lastError,
            "$sent uploaded".takeIf { sent > 0 },
            "$matched matched".takeIf { matched > 0 },
            "$cached previously confirmed".takeIf { cached > 0 },
            "$failed failed".takeIf { failed > 0 },
            "$ignored without checksums".takeIf { ignored > 0 },
        ).joinToString(" · ").ifBlank { "No export files found" }
        return finish(message, failed == 0)
    }

    private class Rejected(message: String, val fileOnly: Boolean = false) : Exception(message)

    private data class LocalFileInfo(val sha: String, val bytes: Long)

    private fun hashLocal(treeUri: Uri, kind: String, name: String): LocalFileInfo? {
        return runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            var total = 0L
            val input = writer.openInputStream(treeUri, kind, name) ?: return null
            input.use { inp ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = inp.read(buffer)
                    if (read <= 0) break
                    md.update(buffer, 0, read)
                    total += read
                }
            }
            val hex = Sha256.digestHex(md.digest())
            LocalFileInfo(hex, total)
        }.getOrNull()
    }

    private fun connection(url: URL, token: String, sha: String) = (url.openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 10_000
        readTimeout = 30_000
        setRequestProperty("X-Vault-Token", token)
        setRequestProperty("X-Sha256", sha)
    }

    private fun reject(code: Int): Nothing =
        throw Rejected(Receiver.error(code), fileOnly = code in setOf(409, 413, 422))

    private fun exists(url: URL, token: String, sha: String): Boolean {
        val conn = connection(url, token, sha)
        try {
            return when (val code = conn.responseCode) {
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { reader ->
                        val chars = CharArray(8193)
                        var used = 0
                        while (used < chars.size) {
                            val read = reader.read(chars, used, chars.size - used)
                            if (read < 0) break
                            used += read
                        }
                        if (used == chars.size) throw Rejected("Receiver response too large")
                        String(chars, 0, used)
                    }
                    when (Receiver.matches(body)) {
                        true -> true
                        false -> reject(409)
                        null -> throw Rejected("Expected a JSON match response")
                    }
                }
                404 -> false
                else -> reject(code)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun upload(url: URL, token: String, tree: Uri, dir: String, name: String, info: LocalFileInfo) {
        val conn = connection(url, token, info.sha)
        try {
            conn.requestMethod = "PUT"
            conn.doOutput = true
            conn.readTimeout = 300_000
            conn.setFixedLengthStreamingMode(info.bytes)
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            val input = writer.openInputStream(tree, dir, name) ?: throw Rejected("File unavailable", true)
            input.use { source -> conn.outputStream.use { source.copyTo(it, 64 * 1024) } }
            val code = conn.responseCode
            if (code !in 200..299) reject(code)
        } finally {
            conn.disconnect()
        }
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
