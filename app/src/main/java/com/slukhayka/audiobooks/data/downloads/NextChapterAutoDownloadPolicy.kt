package com.slukhayka.audiobooks.data.downloads

import com.slukhayka.audiobooks.data.db.ChapterEntity

/** The current route's capabilities, read at the moment eligibility is checked. */
data class AutoDownloadNetwork(
    val wifi: Boolean,
    val metered: Boolean,
    val validated: Boolean
)

/**
 * #2062 — the narrow policy of voluntary next-chapter auto-download: the
 * next chapter after the chapter actually playing, and only over an
 * unmetered validated Wi-Fi route while the listener opted in.
 */
object NextChapterAutoDownloadPolicy {

    fun nextChapterId(chapters: List<ChapterEntity>, currentChapterIndex: Int): String? {
        if (currentChapterIndex !in chapters.indices) return null
        return chapters.getOrNull(currentChapterIndex + 1)?.id
    }

    fun networkAllows(network: AutoDownloadNetwork?): Boolean =
        network != null && network.wifi && !network.metered && network.validated

    fun triggerChapterId(
        chapters: List<ChapterEntity>,
        currentChapterIndex: Int,
        currentChapterId: String?,
        enabled: Boolean,
        network: AutoDownloadNetwork?
    ): String? {
        if (!enabled || !networkAllows(network)) return null
        val current = chapters.getOrNull(currentChapterIndex) ?: return null
        if (currentChapterId != null && current.id != currentChapterId) return null
        return nextChapterId(chapters, currentChapterIndex)
    }
}
