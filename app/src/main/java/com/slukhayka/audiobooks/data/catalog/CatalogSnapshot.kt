package com.slukhayka.audiobooks.data.catalog

import com.slukhayka.audiobooks.data.LanguageCode
import com.slukhayka.audiobooks.data.recommend.GraphSignatureVerifier
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.LibriVoxCover
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceRegistry
import java.net.URI

/** The same signed, public, metadata-only snapshot ships offline and over HTTPS. */
internal class CatalogSnapshot private constructor(val revision: Long, val rows: List<String>) {
    // Read the language column without creating tens of thousands of SourceBooks at startup.
    fun languages(): List<String> = rows.asSequence()
        .map { it.substringAfter('\t').substringAfter('\t').substringBefore('\t') }
        .distinct().toList()

    // Only skip rows whose exact signed bytes already reached a completed import.
    fun prefixDigest(count: Int): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for (index in 0 until count) {
            digest.update(rows[index].toByteArray())
            digest.update(10.toByte())
        }
        return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
    }

    fun unchangedPrefix(count: Int, expected: String?): Int =
        if (count in 1..rows.size && expected != null && prefixDigest(count) == expected) count else 0

    companion object {
        const val ASSET = "catalog-v1.tsv"
        private const val URL = "https://openclaw-home.tail10002e.ts.net:10000/catalog-v1.tsv"
        private const val MAX_BYTES = 8 * 1024 * 1024
        private val verifier = GraphSignatureVerifier(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEy5uPSFJUm5rEbypPNiMHSH/2cDYGqcV6pNkBFbfu87sjerF6MmvR9hbug0GY2HZHWN6d9/Z1ymMZFj3ce59w7w=="
        )
        private val archivePage = Regex("https://archive[.]org/details/[A-Za-z0-9][A-Za-z0-9_.-]*")

        fun parse(text: String): CatalogSnapshot {
            require(text.length <= MAX_BYTES && text.endsWith('\n'))
            val body = text.substringAfter('\n')
            require(verifier.verify(body, text.substringBefore('\n')))
            val header = body.substringBefore('\n').split('\t')
            require(header.size == 3 && header[0] == "slukhayka-v1")
            val revision = header[1].toLong()
            val rows = body.substringAfter('\n').removeSuffix("\n").split('\n')
            require(revision > 0 && rows.size == header[2].toInt() && rows.size in 1..80000)
            return CatalogSnapshot(revision, rows)
        }

        // Resume a partially committed import even on the same day.
        fun shouldCheckForUpdate(now: Long, checked: Long, installed: Long, pending: Long): Boolean =
            pending > installed || now - checked !in 0L until 86_400_000L

        // A cheap range probe can suppress a download, never authorize one.
        suspend fun newer(fetcher: HttpFetcher, installed: Long): CatalogSnapshot? {
            val probe = fetcher.getRangeStream(URL, mapOf("Range" to "bytes=0-191")) ?: return null
            val header = probe.stream.bufferedReader().use { reader ->
                val buffer = CharArray(192)
                var count = 0
                while (count < buffer.size) {
                    val read = reader.read(buffer, count, buffer.size - count)
                    if (read < 0) break
                    count += read
                }
                String(buffer, 0, count).split('\n').getOrNull(1)
            }
            val revision = header?.split('\t')?.getOrNull(1)?.toLongOrNull() ?: return null
            if (revision <= installed) return null
            val text = fetcher.conditionalUtf8(URL, MAX_BYTES, null) ?: return null
            return parse(text).takeIf { it.revision > installed }
        }

        fun book(row: String): SourceBook {
            val fields = row.split('\t')
            require(fields.size == 6)
            val (source, url, language, duration, title) = fields
            val author = fields[5]
            val facts = requireNotNull(SourceRegistry.facts(source))
            require(!facts.scam && source != "local" && source != "telegram")
            require(language != "ru" && LanguageCode.normalize(language) == language)
            require(facts.contentLanguage.isEmpty() || facts.contentLanguage == language)
            require(title.isNotBlank() && title.length <= 300 && author.isNotBlank() && author.length <= 200)
            val uri = URI(url)
            require(url.length <= 2000 && uri.scheme == "https" && uri.rawAuthority == uri.host &&
                uri.rawQuery == null && uri.rawFragment == null && uri.path.length > 1)
            if (source == "librivox") require(archivePage.matches(url))
            else require(uri.host == URI(facts.homeUrl).host)
            return SourceBook(
                title = title, author = author, language = language, sourceId = source, url = url,
                coverImageUrl = LibriVoxCover.resolve(null, source, url),
                totalDurationSeconds = duration.toLong().also { require(it >= 0) }
            )
        }
    }
}
