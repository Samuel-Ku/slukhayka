package com.slukhayka.audiobooks.data.metadata

import com.slukhayka.audiobooks.data.catalog.CatalogAvailabilityPolicy
import com.slukhayka.audiobooks.data.privacy.AudioNoticePolicy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.slukhayka.audiobooks.data.source.SourceRegistry
import com.slukhayka.audiobooks.data.source.SourceAccessCandidate
import com.slukhayka.audiobooks.data.source.headersFor

/** A clean request never carries browser cookies or other session material. */
enum class CleanProfileProbeVerdict { PLAYABLE, BLOCKED, UNAVAILABLE }

fun interface CleanProfileProber {
    suspend fun probe(url: String, headers: Map<String, String>): CleanProfileProbeVerdict
}

data class VerifiedSourceProfile(
    val sourceId: String,
    val editionId: String,
    /** The recovery Player has opened the candidate, not merely parsed its URL. */
    val playerOpened: Boolean,
    val source: SourceAccessCandidate,
    val profile: BookProfile
)

enum class ProfilePublication { PUBLISHED, LOCAL_ONLY }

internal enum class ProfileRecheckReason { DUPLICATE_AUDIO, MISSING_CHAPTER }

private val chapterLabel = Regex("^(розділ|chapter|rozdział)\\s+([0-9]+)\\.?$", RegexOption.IGNORE_CASE)

/** Local suspicion only: neither repeated audio nor a numbering gap proves substitution. */
internal fun profileRecheckReason(
    profile: BookProfile,
    urls: List<HttpUrl?> = profile.chapters.map { chapter ->
        chapter.streamUrl.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()
    }
): ProfileRecheckReason? {
    if (urls.filterNotNull().distinct().size < urls.count { it != null }) {
        return ProfileRecheckReason.DUPLICATE_AUDIO
    }
    // Only whole, explicitly labelled chapter numbers count. Dates, bare
    // numbers, part/subchapter labels and mixed titles make no completeness claim.
    val numbered = profile.chapters.map { chapter ->
        val match = chapterLabel.matchEntire(chapter.title.trim()) ?: return null
        val number = match.groupValues[2].toIntOrNull() ?: return null
        match.groupValues[1].lowercase(java.util.Locale.ROOT) to number
    }
    if (numbered.isEmpty() || numbered.first().second != 1 ||
        numbered.any { it.first != numbered.first().first }
    ) return null
    val pairs = numbered.zipWithNext()
    return if (pairs.all { (previous, next) -> next.second > previous.second } &&
        pairs.any { (previous, next) -> next.second.toLong() - previous.second > 1L }
    ) ProfileRecheckReason.MISSING_CHAPTER else null
}

/**
 * A verified shortcut cannot conceal refused, session-bound or repeated audio.
 * ProfileChapter has no start/end offsets: repeating a physical URL would play
 * the same recording twice. This is a reason to recheck, not proof of fraud.
 */
private fun shareableProfile(profile: BookProfile): BookProfile? =
    ProfileUrlPolicy.stableChapters(profile)?.takeIf { stable ->
        val audioUrls = stable.chapters.map { chapter ->
            chapter.streamUrl.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()
        }
        audioUrls.isNotEmpty() && audioUrls.all { url ->
            url != null && !AudioNoticePolicy.isBlockedAudio(url)
        } && profileRecheckReason(stable, audioUrls) == null
    }

object VerifiedSourceProfileFreshness {
    const val FRESHNESS_MILLIS = CatalogAvailabilityPolicy.VERIFIED_PROFILE_TTL_MS

    fun isFresh(resolvedAtMillis: Long, nowMillis: Long): Boolean =
        CatalogAvailabilityPolicy.isVerifiedProfileFresh(resolvedAtMillis, nowMillis)
}

sealed interface VerifiedProfileReadOutcome {
    data class Ready(val entry: SharedProfileEntry) : VerifiedProfileReadOutcome
    data object BrowserRequired : VerifiedProfileReadOutcome
    data object Missing : VerifiedProfileReadOutcome
}

/**
 * The browser-recovery entry point reads only the profiles that the publisher
 * marked verified, then probes them without browser cookies. A blocked or
 * stale URL is an explicit browser-required outcome, never an automatic loop.
 */
class VerifiedSourceProfileReader(
    private val store: SharedBookMetaStore?,
    private val cleanProber: CleanProfileProber,
    private val contentAssessments: SourceContentAssessmentLookup = SourceContentAssessmentLookup { _, _ -> null },
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) {
    constructor(store: SharedBookMetaStore?, cleanProber: CleanProfileProber, clock: () -> Long) :
        this(store, cleanProber, SourceContentAssessmentLookup { _, _ -> null }, clock)

    suspend fun read(sourceId: String, editionId: String): VerifiedProfileReadOutcome {
        val content = contentAssessments.get(sourceId, editionId)?.takeIf { it.sourceId == sourceId && it.editionId == editionId }
        if (content?.confirmedMismatch == true) return VerifiedProfileReadOutcome.Missing
        if (content?.needsRecheck == true) return VerifiedProfileReadOutcome.BrowserRequired
        // Decodable audio does not prove that it is the requested work.
        if (SourceRegistry.isScam(sourceId)) return VerifiedProfileReadOutcome.Missing
        val entry = runCatching { store?.getProfileEntry(sourceId, editionId) }.getOrNull()
            ?: return VerifiedProfileReadOutcome.Missing
        if (entry.provenanceSource != ProfileProvenance.SOURCE_VERIFIED ||
            !VerifiedSourceProfileFreshness.isFresh(entry.resolvedAt, nowMillis()) ||
            shareableProfile(entry.profile) == null
        ) return VerifiedProfileReadOutcome.BrowserRequired
        val url = entry.profile.chapters.first().streamUrl
        return if (runCatching { cleanProber.probe(url, headersFor(sourceId, url)) }.getOrNull() == CleanProfileProbeVerdict.PLAYABLE) {
            VerifiedProfileReadOutcome.Ready(entry)
        } else {
            VerifiedProfileReadOutcome.BrowserRequired
        }
    }
}

/**
 * #431 — publishes a Source×Edition shortcut only after two independent facts:
 * the local Player opened it, and a clean cookie-free request can open it too.
 * The optional store is best effort; a missing or failing Firebase write leaves
 * the successful local recovery untouched.
 */
class VerifiedSourceProfilePublisher(
    private val store: SharedBookMetaStore?,
    private val cleanProber: CleanProfileProber,
    private val contentAssessments: SourceContentAssessmentLookup = SourceContentAssessmentLookup { _, _ -> null },
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) {
    constructor(store: SharedBookMetaStore?, cleanProber: CleanProfileProber, clock: () -> Long) :
        this(store, cleanProber, SourceContentAssessmentLookup { _, _ -> null }, clock)

    suspend fun publish(candidate: VerifiedSourceProfile): ProfilePublication {
        if (candidate.sourceId.isBlank() || candidate.sourceId != candidate.source.sourceId ||
            SourceRegistry.isScam(candidate.sourceId) ||
            !candidate.playerOpened || candidate.editionId.isBlank()) {
            return ProfilePublication.LOCAL_ONLY
        }
        val recorder = contentAssessments as? SourceContentAssessmentStore
        val checkpoint = recorder?.automaticCheckpoint(candidate.sourceId, candidate.editionId)
        val reason = profileRecheckReason(candidate.profile)
        if (reason != null) {
            if (checkpoint != null) recorder?.recordAutomatic(checkpoint, reason, nowMillis())
            return ProfilePublication.LOCAL_ONLY
        }
        if (contentAssessments.requiresProfileRecheck(candidate.sourceId, candidate.editionId) &&
            recorder?.isAutomatic(candidate.sourceId, candidate.editionId) != true) return ProfilePublication.LOCAL_ONLY
        val stableProfile = shareableProfile(candidate.profile)
            ?: return ProfilePublication.LOCAL_ONLY
        val probeUrl = stableProfile.chapters.first().streamUrl
        val approvedHeaders = headersFor(candidate.sourceId, probeUrl)
        if (runCatching { cleanProber.probe(probeUrl, approvedHeaders) }.getOrNull() != CleanProfileProbeVerdict.PLAYABLE) {
            return ProfilePublication.LOCAL_ONLY
        }
        if (checkpoint != null && recorder?.recordAutomatic(checkpoint, null, nowMillis()) != true) return ProfilePublication.LOCAL_ONLY
        val target = store ?: return ProfilePublication.LOCAL_ONLY
        // ADR-0039 §7 — an unchanged verified record is not rewritten: a
        // second write would roll `resolvedAt` forward and burn quota without
        // adding a fact.
        val existing = runCatching {
            target.getProfileEntry(candidate.sourceId, candidate.editionId)
        }.getOrNull()
        if (existing?.provenanceSource == ProfileProvenance.SOURCE_VERIFIED &&
            existing.profile == stableProfile
        ) {
            return ProfilePublication.PUBLISHED
        }
        return runCatching {
            target.putProfile(
                sourceId = candidate.sourceId,
                editionId = candidate.editionId,
                profile = stableProfile,
                provenance = ProfileProvenance(ProfileProvenance.SOURCE_VERIFIED, nowMillis())
            )
            ProfilePublication.PUBLISHED
        }.getOrDefault(ProfilePublication.LOCAL_ONLY)
    }
}
