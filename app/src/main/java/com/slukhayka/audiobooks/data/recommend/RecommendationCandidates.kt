package com.slukhayka.audiobooks.data.recommend

import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.CatalogEditionMetadata
import com.slukhayka.audiobooks.data.source.contentLanguageVisible
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkFacts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * #732 / ADR-0041 — the recommendation row's candidate pool is the Mirror:
 * the local Works, including ones the listener has NOT imported. The row is
 * therefore stable offline and needs no ephemeral union refresh, and the card
 * id is the Work key the ordinary card coordinator resolves on tap (importing
 * through the real doors).
 *
 * Pure JVM so the pool composition is unit-testable without a ViewModel.
 */
fun recommendationCandidates(
    works: List<WorkEntity>,
    /**
     * #484 — the genre/description already known per Work (one bulk read).
     * A missing fact is honestly absent, never fetched per candidate.
     */
    facts: Map<String, WorkFacts> = emptyMap()
): List<RecommendationEngine.Candidate> =
    works.map { work ->
        val key = recommendationWorkKey(work)
        val fact = facts[key]
        RecommendationEngine.Candidate(
            id = key,
            title = work.title,
            author = work.author,
            genre = fact?.genre.orEmpty(),
            series = work.seriesTitle.orEmpty(),
            description = fact?.description.orEmpty(),
            coverImageUrl = work.coverImageUrl
        )
    }

/**
 * #484 — the warm-up queue order: library Works first, then the Works an
 * active feed already showed, then the rest; ties break by id so the batch is
 * deterministic. Pure, so the priority is pinned without a ViewModel.
 */
fun orderedForWarmUp(
    candidates: List<RecommendationEngine.Candidate>,
    libraryKeys: Set<String>,
    activeFeedKeys: Set<String>
): List<RecommendationEngine.Candidate> =
    candidates.sortedWith(
        compareByDescending<RecommendationEngine.Candidate> { it.id in libraryKeys }
            .thenByDescending { it.id in activeFeedKeys }
            .thenBy { it.id }
    )

/** Reviews survive removal from the personal library. Their keys are Work IDs. */
internal fun catalogRatings(
    works: List<WorkEntity>,
    ratings: Map<String, Int>,
    facts: Map<String, WorkFacts>
): List<RecommendationPersonalization.WorkBehavior> {
    if (ratings.isEmpty()) return emptyList()
    return works.mapNotNull { work ->
        val rating = ratings[work.id] ?: return@mapNotNull null
        val key = recommendationWorkKey(work)
        RecommendationPersonalization.WorkBehavior(
            workId = key, title = work.title, author = work.author,
            genre = facts[key]?.genre.orEmpty(), series = work.seriesTitle.orEmpty(), rating = rating
        )
    }
}

/** The stable Work identity the recommendation row keys on. */
fun recommendationWorkKey(work: WorkEntity): String = work.mergeKey.ifBlank { work.id }

/** Only recommend sourced, non-deleted works that match the listener's languages. */
internal fun AudiobookDao.observeRecommendationWorks(languages: Flow<Set<String>>): Flow<List<WorkEntity>> =
    combine(
        observeCatalogWorks(),
        observeCatalogEditionMetadata(),
        languages,
        ::recommendationWorksInContentLanguages
    )

/** ADR-0029: hide a Work only when every rendition has a known excluded language. */
fun recommendationWorksInContentLanguages(
    works: List<WorkEntity>,
    editions: List<CatalogEditionMetadata>,
    selection: Set<String>
): List<WorkEntity> {
    if (selection.isEmpty()) return works
    val byWork = editions.groupBy { it.workId }
    return works.filter { work ->
        val renditions = byWork[work.id].orEmpty()
        renditions.isEmpty() || renditions.any {
            contentLanguageVisible(it.language.orEmpty(), selection)
        }
    }
}
