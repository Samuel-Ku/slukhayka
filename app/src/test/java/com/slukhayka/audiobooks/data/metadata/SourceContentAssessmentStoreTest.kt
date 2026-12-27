package com.slukhayka.audiobooks.data.metadata

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SourceContentAssessmentStoreTest {
    @Test fun evidenceSurvivesReopeningAndRejectsLateOrWrongScopeResults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("source_content_assessments", Context.MODE_PRIVATE).edit().clear().commit()
        val store = SourceContentAssessmentStore(context)
        store.report("source", "edition", SourceContentFinding.MISSING_CHAPTER, 10L, "Numbered gap")
        assertEquals(SourceContentConfidence.SUSPECTED, store.get("source", "edition")!!.confidence)
        val old = store.beginRecheck("source", "edition")
        val current = store.beginRecheck("source", "edition")
        val mismatch = SourceContentAssessment("source", "edition", SourceContentFinding.WRONG_WORK,
            SourceContentConfidence.CONFIRMED, 20L, "Complete recording reviewed against the Work")
        assertFalse(store.complete(old, mismatch))
        assertFalse(store.complete(current, mismatch.copy(editionId = "other")))
        assertTrue(store.complete(current, mismatch))
        val reopened = SourceContentAssessmentStore(context)
        assertEquals(mismatch, reopened.get("source", "edition"))
        assertNull(reopened.get("source", "other"))
        reopened.report("source", "edition", SourceContentFinding.FULL_TEXT, 30L, "Unconfirmed report")
        assertEquals(mismatch, reopened.get("source", "edition"))
        val recheck = reopened.beginRecheck("source", "edition")
        assertFalse(reopened.complete(recheck, mismatch.copy(checkedAtMillis = 19L)))
        val cleared = mismatch.copy(finding = SourceContentFinding.FULL_TEXT, checkedAtMillis = 40L)
        assertTrue(reopened.complete(recheck, cleared))
        assertFalse(reopened.complete(recheck, mismatch))
        assertEquals(cleared, reopened.get("source", "edition"))
    }
    @Test fun publisherRecordsStructuralEvidenceAndClearsOnlyItsOwnSuspicion() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("source_content_assessments", Context.MODE_PRIVATE).edit().clear().commit()
        val assessments = SourceContentAssessmentStore(context)
        var now = 100L
        var probes = 0
        val prober = CleanProfileProber { _, _ -> probes++; CleanProfileProbeVerdict.PLAYABLE }
        val publisher = VerifiedSourceProfilePublisher(null, prober, contentAssessments = assessments, nowMillis = { now })
        fun candidate(chapters: List<ProfileChapter>) = VerifiedSourceProfile("soundbooks", "edition", true,
            com.slukhayka.audiobooks.data.source.SourceAccessCandidate("soundbooks"), BookProfile(chapters = chapters))
        val one = ProfileChapter("Розділ 1", "https://example.test/one.mp3", 10L)
        val two = ProfileChapter("Розділ 2", "https://example.test/two.mp3", 10L)
        val good = candidate(listOf(one, two))
        for ((chapters, finding) in listOf(
            listOf(one, two.copy(streamUrl = one.streamUrl)) to SourceContentFinding.DUPLICATE_AUDIO,
            listOf(one, two.copy(title = "Розділ 3")) to SourceContentFinding.MISSING_CHAPTER)) {
            publisher.publish(candidate(chapters))
            val row = SourceContentAssessmentStore(context).get("soundbooks", "edition")!!
            assertEquals(finding, row.finding)
            assertEquals(SourceContentConfidence.SUSPECTED, row.confidence)
            assertFalse(row.evidence.contains("https://"))
            now++
            VerifiedSourceProfilePublisher(null, CleanProfileProber { _, _ -> CleanProfileProbeVerdict.UNAVAILABLE },
                contentAssessments = assessments, nowMillis = { now }).publish(good)
            assertEquals(row, assessments.get("soundbooks", "edition"))
            publisher.publish(good)
            assertNull(assessments.get("soundbooks", "edition"))
            now++
        }
        assertEquals(2, probes)
        assessments.report("soundbooks", "edition", SourceContentFinding.MISSING_CHAPTER, now++, "Manual review")
        publisher.publish(good)
        assertEquals("Manual review", assessments.get("soundbooks", "edition")!!.evidence)
        assertEquals(2, probes)
        val request = assessments.beginRecheck("soundbooks", "edition")
        assessments.complete(request, SourceContentAssessment("soundbooks", "edition", SourceContentFinding.WRONG_WORK,
            SourceContentConfidence.CONFIRMED, now++, "Reviewed recording"))
        publisher.publish(good)
        assertTrue(assessments.get("soundbooks", "edition")!!.confirmedMismatch)
        assertEquals(2, probes)
        val accepted = SourceContentAssessment("soundbooks", "edition", SourceContentFinding.FULL_TEXT,
            SourceContentConfidence.CONFIRMED, now++, "Reviewed complete recording")
        assertTrue(assessments.complete(assessments.beginRecheck("soundbooks", "edition"), accepted))
        val shared = com.slukhayka.audiobooks.testing.FakeSharedBookMetaStore()
        val publishing = VerifiedSourceProfilePublisher(shared, prober, contentAssessments = assessments, nowMillis = { now })
        assertEquals(ProfilePublication.PUBLISHED, publishing.publish(good))
        assertEquals(accepted, assessments.get("soundbooks", "edition"))
        assertEquals(3, probes)
    }

}
