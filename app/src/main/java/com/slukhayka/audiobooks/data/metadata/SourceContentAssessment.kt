package com.slukhayka.audiobooks.data.metadata

/** An explicit content finding, never inferred from duration or a successful HTTP probe. */
enum class SourceContentFinding { FULL_TEXT, EXCERPT, ABRIDGED, ADVERTISEMENT, WRONG_WORK, DUPLICATE_AUDIO, MISSING_CHAPTER }
enum class SourceContentConfidence { SUSPECTED, CONFIRMED }

data class SourceContentAssessment(
    val sourceId: String,
    val editionId: String,
    val finding: SourceContentFinding,
    val confidence: SourceContentConfidence,
    val checkedAtMillis: Long,
    val evidence: String
) {
    init {
        require(sourceId.isNotBlank() && editionId.isNotBlank())
        require(checkedAtMillis >= 0L && evidence.isNotBlank())
    }

    /** Abbreviated renditions can be truthful Editions; an advertisement or another Work cannot. */
    val confirmedMismatch: Boolean get() = confidence == SourceContentConfidence.CONFIRMED &&
        finding in setOf(SourceContentFinding.ADVERTISEMENT, SourceContentFinding.WRONG_WORK)
    val needsRecheck: Boolean get() = confidence == SourceContentConfidence.SUSPECTED ||
        finding == SourceContentFinding.DUPLICATE_AUDIO || finding == SourceContentFinding.MISSING_CHAPTER
    val verifiedClean: Boolean get() = confidence == SourceContentConfidence.CONFIRMED &&
        !confirmedMismatch && !needsRecheck
}

/** A lookup must return evidence for this exact source and Edition, never the source globally. */
fun interface SourceContentAssessmentLookup {
    fun get(sourceId: String, editionId: String): SourceContentAssessment?
}

internal fun SourceContentAssessmentLookup.requiresProfileRecheck(sourceId: String, editionId: String): Boolean {
    val assessment = get(sourceId, editionId) ?: return false
    if (assessment.sourceId != sourceId || assessment.editionId != editionId) return false
    return assessment.confirmedMismatch || assessment.needsRecheck
}
