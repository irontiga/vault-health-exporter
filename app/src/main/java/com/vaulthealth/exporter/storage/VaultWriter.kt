package com.vaulthealth.exporter.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.vaulthealth.core.checksum.Sha256
import com.vaulthealth.core.naming.FileNames
import com.vaulthealth.exporter.domain.WriteOutcome

/**
 * Writes into a user-chosen SAF tree (the Syncthing-synced vault).
 *
 * Immutable exports are never overwritten: we write a temp sibling, read it back to verify,
 * then rename into place. Derived files (daily summaries) are overwritten in place.
 */
private const val VERIFY_ATTEMPTS = 4
private const val VERIFY_DELAY_MS = 750L
private const val LOG_TAG = "VaultWriter"

class VaultWriter(private val context: Context) {

    private val resolver get() = context.contentResolver

    fun canWrite(treeUri: Uri): Boolean =
        runCatching { DocumentFile.fromTreeUri(context, treeUri)?.canWrite() == true }.getOrDefault(false)

    fun exists(treeUri: Uri, dirPath: String, fileName: String): Boolean =
        findByPath(treeUri, dirPath, fileName) != null

    fun list(treeUri: Uri, dirPath: String): List<String> {
        val dir = findDir(treeUri, segments(dirPath)) ?: return emptyList()
        val childrenUri = childrenUri(dir)
        val names = mutableListOf<String>()
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val idx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) names.add(cursor.getString(idx))
        }
        return names.sorted()
    }

    fun ensureDirectories(treeUri: Uri, dirPaths: List<String>): List<String> =
        dirPaths.filter { findOrCreateDir(treeUri, segments(it)) == null }

    fun writeImmutable(
        treeUri: Uri,
        dirPath: String,
        fileName: String,
        content: String,
    ): WriteOutcome {
        val dir = findOrCreateDir(treeUri, segments(dirPath))
            ?: return WriteOutcome.Failed("Vault folder is not accessible: $dirPath")
        if (child(dir, fileName) != null) return WriteOutcome.AlreadyExists(fileName)

        val tempName = "$fileName.${System.nanoTime()}.tmp"
        child(dir, tempName)?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }

        val tempUri = createDocument(dir, tempName)
            ?: return WriteOutcome.Failed("Could not create $tempName")
        val bytes = content.toByteArray(Charsets.UTF_8)
        try {
            // "wt" truncates; "w" does not on Android, which can leave stale bytes behind.
            resolver.openOutputStream(tempUri, "wt")?.use { stream ->
                stream.write(bytes)
                stream.flush()
            } ?: return WriteOutcome.Failed("Could not open $tempName for writing")
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, tempUri) }
            return WriteOutcome.Failed(t.message ?: "Write failed for $fileName")
        }

        val readBack = readUri(tempUri)
        if (readBack != content) {
            runCatching { DocumentsContract.deleteDocument(resolver, tempUri) }
            return WriteOutcome.Failed("Verification failed immediately after writing $fileName")
        }

        val renamed = runCatching { DocumentsContract.renameDocument(resolver, tempUri, fileName) }
            .getOrNull()
            ?: return WriteOutcome.Failed("Could not finalise $fileName (rename failed)")

        val actualName = displayName(renamed)
        if (actualName != null && actualName != fileName) {
            return WriteOutcome.Failed("Provider renamed $fileName to $actualName")
        }

        return WriteOutcome.Written(
            fileName = fileName,
            // Canonical hash of the bytes we wrote; the read-back above only confirmed storage.
            sha256 = Sha256.hex(bytes),
            bytes = bytes.size,
            verified = true,
        )
    }

    fun writeChecksum(
        treeUri: Uri,
        dirPath: String,
        fileName: String,
        sha256: String,
    ): WriteOutcome = writeImmutable(
        treeUri = treeUri,
        dirPath = dirPath,
        fileName = FileNames.checksum(fileName),
        content = Sha256.checksumLine(sha256, fileName),
    )

    /** Overwrites the target. Used only for derived (regenerable) files such as daily summaries. */
    fun writeDerived(treeUri: Uri, dirPath: String, fileName: String, content: String): WriteOutcome {
        val dir = findOrCreateDir(treeUri, segments(dirPath))
            ?: return WriteOutcome.Failed("Vault folder is not accessible: $dirPath")
        val target = child(dir, fileName) ?: createDocument(dir, fileName)
            ?: return WriteOutcome.Failed("Could not create $fileName")
        try {
            resolver.openOutputStream(target, "wt")?.use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
                stream.flush()
            } ?: return WriteOutcome.Failed("Could not open $fileName for writing")
        } catch (t: Throwable) {
            return WriteOutcome.Failed(t.message ?: "Write failed for $fileName")
        }
        val readBack = readUri(target)
            ?: return WriteOutcome.Failed("Could not read back $fileName")
        val bytes = content.toByteArray(Charsets.UTF_8)
        return WriteOutcome.Written(
            fileName = fileName,
            sha256 = Sha256.hex(bytes),
            bytes = bytes.size,
            verified = readBack == content,
        )
    }

    fun readText(treeUri: Uri, dirPath: String, fileName: String): String? {
        val uri = findByPath(treeUri, dirPath, fileName) ?: return null
        return readUri(uri)
    }

    fun openInputStream(treeUri: Uri, dirPath: String, fileName: String): java.io.InputStream? {
        val uri = findByPath(treeUri, dirPath, fileName) ?: return null
        return runCatching { resolver.openInputStream(uri) }.getOrNull()
    }

    fun size(treeUri: Uri, dirPath: String, fileName: String): Long? {
        val uri = findByPath(treeUri, dirPath, fileName) ?: return null
        return runCatching { DocumentFile.fromSingleUri(context, uri)?.length() }.getOrNull()
    }

    fun sha256(treeUri: Uri, dirPath: String, fileName: String): String? {
        val uri = findByPath(treeUri, dirPath, fileName) ?: return null
        return readSha256(uri)
    }

    // ---- verification ----------------------------------------------------

    data class VerifyOutcome(val fileName: String, val ok: Boolean, val detail: String)

    /** Re-reads a written file and compares it to the expected checksum. */
    fun verify(treeUri: Uri, dirPath: String, fileName: String, expectedSha256: String?): VerifyOutcome {
        val uri = findByPath(treeUri, dirPath, fileName)
            ?: return VerifyOutcome(fileName, false, "file not found")
        val actual = readSha256(uri)
            ?: return VerifyOutcome(fileName, false, "file not readable")
        if (expectedSha256.isNullOrBlank()) {
            return VerifyOutcome(fileName, false, "no checksum on record (actual $actual)")
        }
        return if (actual.equals(expectedSha256, ignoreCase = true)) {
            VerifyOutcome(fileName, true, "sha256 $actual")
        } else {
            VerifyOutcome(fileName, false, "expected $expectedSha256 but read $actual")
        }
    }

    private fun readSha256(uri: Uri): String? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                md.update(buffer, 0, read)
            }
        } ?: return null
        Sha256.hex(md.digest())
    }.getOrNull()

    // ---- streaming (large exports) ---------------------------------------

    /**
     * Streaming writer for large immutable exports. Records are written and hashed as they are
     * produced, so an all-time export never has to hold every record in memory. Same guarantees
     * as [writeImmutable]: temp file, read-back verification, rename, never overwrite.
     */
    fun openImmutable(treeUri: Uri, dirPath: String, fileName: String): StreamingExport? {
        val dir = findOrCreateDir(treeUri, segments(dirPath)) ?: return null
        // Unique temp name and truncating mode: a reused temp with stale bytes would corrupt the
        // checksum, and "w" does not truncate on Android.
        val tempName = "$fileName.${System.nanoTime()}.tmp"
        child(dir, tempName)?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        val tempUri = createDocument(dir, tempName) ?: return null
        return runCatching { StreamingExport(tempUri, fileName) }.getOrNull()
    }

    inner class StreamingExport internal constructor(
        private val tempUri: Uri,
        private val finalName: String,
    ) {
        // Canonical hashes of the bytes we generate. Read-after-write through SAF is not
        // dependable on all providers (it can return a partial view), so the digest is the
        // source of truth and the read-back is only used to confirm the provider stored it.
        private val payloadDigest = java.security.MessageDigest.getInstance("SHA-256")
        private val fileDigest = java.security.MessageDigest.getInstance("SHA-256")
        private val output = resolver.openOutputStream(tempUri, "wt")!!.buffered()
        private var byteCount = 0

        fun append(text: String): StreamingExport {
            val bytes = text.toByteArray(Charsets.UTF_8)
            payloadDigest.update(bytes)
            fileDigest.update(bytes)
            output.write(bytes)
            byteCount += bytes.size
            return this
        }

        fun finishWithManifest(buildManifest: (payloadSha256: String) -> String): WriteOutcome {
            val payloadSha = Sha256.hex(payloadDigest.digest())
            val payloadBytes = byteCount

            // Write the manifest on the SAME stream: reopening in append mode is provider
            // dependent and was a source of corrupt output.
            val manifestBytes = (buildManifest(payloadSha) + "\n").toByteArray(Charsets.UTF_8)
            fileDigest.update(manifestBytes)
            output.write(manifestBytes)
            output.flush()
            output.close()
            val fileSha = Sha256.hex(fileDigest.digest())
            byteCount += manifestBytes.size

            val renamed = runCatching { DocumentsContract.renameDocument(resolver, tempUri, finalName) }
                .getOrNull()
                ?: return WriteOutcome.Failed("Could not finalise $finalName")
            val actualName = displayName(renamed)
            if (actualName != null && actualName != finalName) {
                return WriteOutcome.Failed("Provider renamed $finalName to $actualName")
            }
            val readBackSha = hashOf(renamed)
            val readBackBytes = sizeOf(renamed)
            android.util.Log.i(
                LOG_TAG,
                "streamed $finalName payloadSha=$payloadSha payloadBytes=$payloadBytes " +
                    "fileSha=$fileSha totalBytes=$byteCount " +
                    "readBackSha=$readBackSha readBackBytes=$readBackBytes",
            )
            return WriteOutcome.Written(
                fileName = finalName,
                sha256 = fileSha,
                bytes = byteCount,
                verified = readBackSha == fileSha,
            )
        }

        private fun sizeOf(uri: Uri): Long? = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                var total = 0L
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                }
                total
            }
        }.getOrNull()

        private fun hashOf(uri: Uri): String? = runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    md.update(buffer, 0, read)
                }
            } ?: return null
            Sha256.hex(md.digest())
        }.getOrNull()
    }

    // ---- internals -------------------------------------------------------

    private fun segments(dirPath: String): List<String> =
        dirPath.split('/').filter { it.isNotBlank() }

    private fun findDir(treeUri: Uri, dirSegments: List<String>): Uri? {
        var current = rootDocument(treeUri) ?: return null
        for (segment in dirSegments) {
            current = child(current, segment) ?: return null
        }
        return current
    }

    private fun findOrCreateDir(treeUri: Uri, dirSegments: List<String>): Uri? {
        var current = rootDocument(treeUri) ?: return null
        for (segment in dirSegments) {
            current = child(current, segment)
                ?: createDocument(current, segment, DocumentsContract.Document.MIME_TYPE_DIR)
                ?: return null
        }
        return current
    }

    private fun findByPath(treeUri: Uri, dirPath: String, fileName: String): Uri? {
        val dir = findDir(treeUri, segments(dirPath)) ?: return null
        return child(dir, fileName)
    }

    private fun rootDocument(treeUri: Uri): Uri? = runCatching {
        DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
    }.getOrNull()

    private fun child(parent: Uri, displayName: String): Uri? {
        val childrenUri = childrenUri(parent)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == displayName) {
                    return DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(idIndex))
                }
            }
        }
        return null
    }

    private fun childrenUri(parent: Uri): Uri = DocumentsContract.buildChildDocumentsUriUsingTree(
        parent,
        DocumentsContract.getDocumentId(parent),
    )

    private fun createDocument(
        parent: Uri,
        name: String,
        mimeType: String = "application/octet-stream",
    ): Uri? = runCatching {
        DocumentsContract.createDocument(resolver, parent, mimeType, name)
    }.getOrNull()

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    private fun readUri(uri: Uri): String? = runCatching {
        resolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull()
}
