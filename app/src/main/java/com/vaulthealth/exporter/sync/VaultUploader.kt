package com.vaulthealth.exporter.sync

import android.content.Context
import android.net.Uri
import com.vaulthealth.core.naming.VaultPaths
import com.vaulthealth.exporter.storage.VaultPrefs
import com.vaulthealth.exporter.storage.VaultWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/**
 * Optional direct upload of immutable NDJSON snapshot/delta files to a self-hosted
 * health-vault server over HTTPS. Local files remain on disk for Syncthing backup.
 */
class VaultUploader(
    private val context: Context,
    private val prefs: VaultPrefs,
    private val writer: VaultWriter,
) {
    data class Result(
        val ok: Boolean,
        val uploaded: Int,
        val skipped: Int,
        val failed: Int,
        val message: String,
    )

    suspend fun syncPending(): Result = withContext(Dispatchers.IO) {
        val state = prefs.snapshot()
        val base = state.syncUrl?.trim()?.trimEnd('/').orEmpty()
        val token = state.syncToken?.trim().orEmpty()
        if (!state.syncEnabled) {
            return@withContext Result(true, 0, 0, 0, "Server sync is off")
        }
        if (base.isBlank() || token.isBlank()) {
            return@withContext finish(false, 0, 0, 0, "Set server URL and token first")
        }
        val treeUri = state.treeUri?.let { Uri.parse(it) }
        if (treeUri == null || !writer.canWrite(treeUri)) {
            return@withContext finish(false, 0, 0, 0, "Vault folder is not writable")
        }

        var uploaded = 0
        var skipped = 0
        var failed = 0
        var ignored = 0
        var lastError: String? = null
        var alreadyUploaded = state.uploadedFiles.toMutableSet()

        try {
            val kinds = listOf(VaultPaths.SNAPSHOTS, VaultPaths.DELTAS)
            outer@ for (kind in kinds) {
                val names = writer.list(treeUri, kind).filter { it.endsWith(".ndjson") }.sorted()
                for (name in names) {
                    // Exports are immutable and always come with a sidecar; stray conflict copies
                    // (e.g. "file (1).ndjson") have none and are ignored.
                    val sidecar = writer.readText(treeUri, kind, "$name.sha256")
                    if (sidecar.isNullOrBlank()) {
                        ignored++
                        continue
                    }
                    // The on-disk bytes are the source of truth. Very old snapshots carried a
                    // stale sidecar digest, so hash the actual file and send that to the server.
                    val info = hashLocal(treeUri, kind, name)
                    if (info == null) {
                        failed++
                        lastError = "Could not read $name"
                        continue
                    }
                    val key = "$kind/$name:${info.sha}"
                    if (key in alreadyUploaded) {
                        skipped++
                        continue
                    }
                    val remote = checkRemote(base, token, kind, name, info.sha)
                    when {
                        remote == RemoteState.MATCH -> {
                            prefs.markUploaded(key)
                            alreadyUploaded.add(key)
                            skipped++
                        }
                        remote == RemoteState.ERROR -> {
                            failed++
                            lastError = "Server unreachable"
                            break@outer
                        }
                        remote == RemoteState.DIFFERENT -> {
                            failed++
                            lastError = "Server has different $kind/$name"
                            continue
                        }
                        else -> {
                            val error = uploadFile(base, token, treeUri, kind, name, info)
                            if (error == null) {
                                prefs.markUploaded(key)
                                alreadyUploaded.add(key)
                                uploaded++
                            } else {
                                failed++
                                lastError = error
                                if (error == "Server unreachable") break@outer
                            }
                        }
                    }
                }
            }
            val message = when {
                failed > 0 -> "Upload failed: ${lastError ?: "$failed file(s)"}"
                uploaded > 0 -> "Uploaded $uploaded file(s) to server" + if (skipped > 0) " · $skipped already synced" else ""
                skipped > 0 -> "Server is up to date ($skipped file(s) already synced)"
                else -> "Nothing to upload yet"
            } + if (ignored > 0) " · ignored $ignored stray " + (if (ignored == 1) "copy" else "copies") else ""
            finish(failed == 0, uploaded, skipped, failed, message)
        } catch (t: Throwable) {
            finish(false, uploaded, skipped, failed + 1, "Upload failed: ${t.message ?: t::class.java.simpleName}")
        }
    }

    private enum class RemoteState { ABSENT, MATCH, DIFFERENT, ERROR }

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
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            LocalFileInfo(hex, total)
        }.getOrNull()
    }

    private fun checkRemote(base: String, token: String, kind: String, name: String, sha: String): RemoteState {
        return try {
            val url = URL("$base/api/v1/file/$kind/${encode(name)}")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8_000
            conn.readTimeout = 30_000
            conn.useCaches = false
            conn.setRequestProperty("X-Vault-Token", token)
            conn.setRequestProperty("X-Sha256", sha)
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            when (code) {
                200 -> if (body.contains("\"match\":true")) RemoteState.MATCH else RemoteState.DIFFERENT
                404 -> RemoteState.ABSENT
                409 -> RemoteState.DIFFERENT
                401, 403, 503 -> throw IllegalStateException(extractError(body, "HTTP $code"))
                else -> throw IllegalStateException(extractError(body, "HTTP $code"))
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (t: Throwable) {
            RemoteState.ERROR
        }
    }

    private fun uploadFile(base: String, token: String, treeUri: Uri, kind: String, name: String, info: LocalFileInfo): String? {
        return try {
            if (info.bytes > Int.MAX_VALUE) return "$name is too large"
            val url = URL("$base/api/v1/file/$kind/${encode(name)}")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "PUT"
            conn.doOutput = true
            conn.useCaches = false
            conn.connectTimeout = 10_000
            conn.readTimeout = 300_000
            // Fixed-length streaming avoids loading a 100 MB+ snapshot into memory.
            conn.setFixedLengthStreamingMode(info.bytes.toInt())
            conn.setRequestProperty("X-Vault-Token", token)
            conn.setRequestProperty("X-Sha256", info.sha)
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            val input = writer.openInputStream(treeUri, kind, name) ?: return "Could not open $name"
            try {
                input.use { inp ->
                    conn.outputStream.use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var sent = 0L
                        while (true) {
                            val read = inp.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            sent += read
                        }
                        out.flush()
                        if (sent != info.bytes) throw IllegalStateException("File changed while uploading $name")
                    }
                }
            } catch (t: Throwable) {
                conn.disconnect()
                return t.message ?: "Upload failed for $name"
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code in 200..299) null else extractError(body, "HTTP $code")
        } catch (t: Throwable) {
            "Server unreachable"
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun extractError(body: String, fallback: String): String {
        val m = Regex("\"error\"\\s*:\\s*\"([^\"]+)\"").find(body)
        return m?.groupValues?.get(1)?.take(160) ?: fallback
    }

    private suspend fun finish(ok: Boolean, uploaded: Int, skipped: Int, failed: Int, message: String): Result {
        runCatching { prefs.setLastUploadResult(Instant.now().toString(), message, ok) }
        return Result(ok, uploaded, skipped, failed, message)
    }
}
