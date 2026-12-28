package com.slukhayka.audiobooks.data.imports

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.InputStream

/**
 * One audio file discovered by [LocalFolderScanner] inside a picked SAF tree
 * (spec #8 Block 4). [openStream] is lazy so the grouping/import core in
 * `LibraryImport.importAudioEntries` stays pure JVM-testable — it never
 * touches a ContentResolver.
 */
data class LocalAudioEntry(
    val fileName: String,
    /**
     * Relative path from the picked root to the file's parent directory
     * (e.g. `SeriesA/Кобзар`), or null for files at the root itself. The full
     * path — not just the folder name — is used as the grouping key so two
     * same-named folders in different branches never merge into one book.
     */
    val parentFolder: String?,
    /**
     * The SAF document URI of the file itself (ADR-0061). When the folder is
     * the storage, this URI is the track's playable address — the import
     * writes it instead of copying bytes into app storage. Null only for
     * entries built without a document (legacy seams).
     */
    val uri: String? = null,
    /**
     * The SAF metadata seen during the walk (ADR-0061 §3): lets a re-scan
     * reuse a remembered hash instead of reading an unchanged file. Zero from
     * the provider means "unknown", so it becomes null — never a fabricated
     * size or timestamp.
     */
    val sizeBytes: Long? = null,
    val lastModifiedMs: Long? = null,
    val openStream: () -> InputStream
)

/**
 * Recursively walks a SAF tree picked via `OpenDocumentTree` and collects the
 * playable audio files (mp3 / m4a / ogg, plus the common audiobook formats
 * m4b and aac). Sub-directories are traversed depth-first; every file keeps
 * its immediate parent folder name so the importer can group a folder of
 * chapter files into one multi-chapter book.
 */
object LocalFolderScanner {

    data class ScanResult(val entries: List<LocalAudioEntry>, val partialDocumentUris: Set<String>)

    /** Extensions treated as playable audiobook audio. */
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "ogg", "m4b", "aac")

    fun scan(context: Context, treeUri: Uri): List<LocalAudioEntry> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        return scan(root, context.contentResolver)
    }

    fun scanForRescan(context: Context, treeUri: Uri): ScanResult {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return ScanResult(emptyList(), emptySet())
        return scanInternal(root, context.contentResolver, deferOnPartial = false)
    }

    class PartialDocumentsException : java.io.IOException("Local folder contains unfinished documents")

    /** Migration must retry an incomplete tree rather than marking it permanently finished. */
    fun scanForMigration(context: Context, treeUri: Uri): List<LocalAudioEntry> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        return scanForMigration(root, context.contentResolver)
    }

    internal fun scanForMigration(root: DocumentFile, resolver: ContentResolver): List<LocalAudioEntry> =
        scanInternal(root, resolver, deferOnPartial = true).entries

    /** Test seam: walk any [DocumentFile] tree (real or fake) with a resolver. */
    fun scan(root: DocumentFile, resolver: ContentResolver): List<LocalAudioEntry> =
        scanInternal(root, resolver, deferOnPartial = false).entries

    private fun scanInternal(root: DocumentFile, resolver: ContentResolver, deferOnPartial: Boolean): ScanResult {
        if (!root.isDirectory) {
            // Defensive: a tree picker yields a directory, but the seam also
            // accepts a single file — import it as one root-level entry.
            val name = root.name ?: return ScanResult(emptyList(), emptySet())
            if (name.substringAfterLast('.', "").lowercase() !in AUDIO_EXTENSIONS) return ScanResult(emptyList(), emptySet())
            val uri = root.uri
            if (isPartial(resolver, uri)) {
                if (deferOnPartial) throw PartialDocumentsException()
                return ScanResult(emptyList(), setOf(uri.toString()))
            }
            return ScanResult(listOf(
                LocalAudioEntry(
                    fileName = name,
                    parentFolder = null,
                    uri = uri.toString(),
                    sizeBytes = root.length().takeIf { it > 0 },
                    lastModifiedMs = root.lastModified().takeIf { it > 0 }
                ) {
                    openOrFail(resolver, uri)
                }
            ), emptySet())
        }
        val result = mutableListOf<LocalAudioEntry>()
        val partial = linkedSetOf<String>()
        collect(dir = root, relativePath = null, resolver = resolver, out = result, partial = partial, deferOnPartial = deferOnPartial)
        return ScanResult(result, partial)
    }

    /**
     * Opens a SAF document, turning a vanished file or a revoked grant into a
     * NAMED refusal instead of a bare NPE.
     *
     * #1186 — `openInputStream` returns null when the document is gone or the
     * permission has been revoked since the scan. `!!` turned that into
     * `NullPointerException` with no uri, no file, no cause: a crash the user
     * cannot act on and a bug report that cannot be diagnosed. The stream is
     * still non-null by contract, so the fix is not a nullable return — it is
     * refusing with a message that names the document.
     */
    // `Resolver.openInputStream` є `final`, а ShadowContentResolver цієї версії
    // не має `setInputStream`, тож гілку `null` інакше не покрити тестом
    // (#1374). Відкриття винесено в параметр: типове значення робить рівно те,
    // що було, а тест підставляє opener, який повертає null.
    internal fun openOrFail(
        resolver: ContentResolver,
        uri: Uri,
        open: (ContentResolver, Uri) -> InputStream? = { r, u -> r.openInputStream(u) },
    ): InputStream =
        open(resolver, uri)
            ?: throw IllegalStateException("SAF document is no longer readable: $uri")

    /** Unknown flags preserve legacy providers. Permission loss and cancellation must escape. */
    private fun isPartial(resolver: ContentResolver, uri: Uri): Boolean = try {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
            column >= 0 && cursor.moveToFirst() && !cursor.isNull(column) &&
                (cursor.getLong(column) and DocumentsContract.Document.FLAG_PARTIAL.toLong()) != 0L
        } ?: false
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun collect(
        dir: DocumentFile,
        relativePath: String?,
        resolver: ContentResolver,
        out: MutableList<LocalAudioEntry>,
        partial: MutableSet<String>,
        deferOnPartial: Boolean
    ) {
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            when {
                child.isDirectory -> {
                    val nextPath = if (relativePath.isNullOrBlank()) name else "$relativePath/$name"
                    collect(dir = child, relativePath = nextPath, resolver = resolver, out = out, partial = partial, deferOnPartial = deferOnPartial)
                }
                child.isFile && name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS -> {
                    val uri = child.uri
                    if (isPartial(resolver, uri)) {
                        if (deferOnPartial) throw PartialDocumentsException()
                        partial += uri.toString()
                        continue
                    }
                    out.add(
                        LocalAudioEntry(
                            fileName = name,
                            parentFolder = relativePath,
                            uri = uri.toString(),
                            sizeBytes = child.length().takeIf { it > 0 },
                            lastModifiedMs = child.lastModified().takeIf { it > 0 }
                        ) {
                            openOrFail(resolver, uri)
                        }
                    )
                }
            }
        }
    }
}
