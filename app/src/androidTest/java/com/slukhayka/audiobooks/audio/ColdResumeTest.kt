package com.slukhayka.audiobooks.audio

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.IsolatedDatabaseTestRunner
import com.slukhayka.audiobooks.MainActivity
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.player.PlaybackResume
import com.slukhayka.audiobooks.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ColdResumeTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun survivesProcessDeath() {
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString("coldResumePhase")
        assumeTrue("Opt in with coldResumePhase=play or verify", phase != null)
        require(phase == "play" || phase == "verify") { "Invalid coldResumePhase" }
        val id = requireNotNull(arguments.getString("coldResumeId"))
        require(Regex("[0-9a-f]{16}").matches(id)) { "coldResumeId must be 16 lowercase hex characters" }
        val app = App.instance
        require(app.packageName == "com.slukhayka.audiobooks.ci.oneplus8pro") { "Dedicated CI package required" }
        require(AudiobookDatabase.databaseNameOverride == IsolatedDatabaseTestRunner.COLD_RESUME_DATABASE) {
            "Cold resume scratch database required"
        }
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val bookId = "cold-resume-$id"
        val chapterId = "$bookId-chapter"
        val editionId = EditionId.forBook("", bookId, "Cold Resume Test", "uk")
        val audio = File(app.filesDir, "$bookId.wav")
        val marker = File(app.filesDir, "$bookId.pid")
        val database = AudiobookDatabase.getDatabase(app)
        val dao = database.audiobookDao()

        if (phase == "play") {
            require(!marker.exists()) { "coldResumeId was already used" }
            assertTrue("Play phase must start empty", vm.playerState.value.currentBook == null)
            writeSilentWav(audio)
            val book = runBlocking {
                require(dao.getAudiobookById(bookId) == null) { "Fixture already exists" }
                database.withTransaction {
                    dao.upsertWork(WorkEntity(bookId, bookId, "Cold resume $id", "Cold Resume Test"))
                    dao.insertAudiobooks(listOf(AudiobookEntity(
                        id = bookId, title = "Cold resume $id", author = "Cold Resume Test",
                        narrator = "Cold Resume Test", description = "Silent process-death fixture",
                        coverDrawableRes = 0, genre = "Test", sourceUrl = audio.toURI().toString(),
                        isDownloaded = true, totalDurationSeconds = 60L, totalChapters = 1
                    )))
                    dao.upsertLibraryEntry(bookId, bookId, false, 1L, 1f, origin = "EXPLICIT_IMPORT")
                    dao.insertEdition(EditionEntity(editionId, bookId, "uk", "Cold Resume Test", 1, 60L))
                    dao.insertChapters(listOf(ChapterEntity(chapterId, bookId, 0, "Silent chapter", 60L, editionId)))
                    val source = SourceEntity("$bookId-source", bookId, editionId, "local", audio.toURI().toString())
                    dao.insertSources(listOf(source))
                    dao.insertTracks(listOf(SourceTrackEntity(
                        id = "$bookId-track", sourceId = source.id, trackIndex = 0,
                        url = audio.toURI().toString(), localFilePath = audio.absolutePath, isDownloaded = true
                    )))
                }
                requireNotNull(dao.getAudiobookById(bookId)).toAudiobookEntity()
            }
            rule.runOnUiThread {
                vm.playerManager.setDefaultSpeed(1f)
                vm.playAudiobook(book, chapterIndex = 0)
            }
            rule.waitUntil(30_000L) {
                vm.playerState.value.currentBook?.id == bookId && (enginePosition(vm) ?: -1L) >= 10_000L
            }
            marker.writeText(Process.myPid().toString())
            val deadline = SystemClock.elapsedRealtime() + 40_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                val sampledAt = SystemClock.elapsedRealtime()
                val position = requireNotNull(enginePosition(vm)) { "Playback stopped before host killed the process" }
                Log.i("ColdResume", "armed id=$id positionMs=$position pid=${Process.myPid()} elapsedMs=$sampledAt")
                Thread.sleep(200L)
            }
            error("Host did not kill the armed process before timeout")
        }

        require(marker.isFile && audio.isFile) { "Play phase evidence is missing" }
        assertNotEquals("Verification must run in a cold process", marker.readText().trim().toInt(), Process.myPid())
        assertTrue("Cold player must be empty before resume", vm.playerState.value.currentBook == null)
        val saved = runBlocking { requireNotNull(dao.getPlaybackProgressSync(bookId)) }
        assertEquals(bookId, saved.bookId)
        assertEquals(editionId, saved.editionId)
        assertEquals(0, saved.currentChapterIndex)
        val savedMs = saved.currentPositionSeconds * 1_000L
        assertTrue("No nonzero periodic progress survived process death", savedMs >= 5_000L)
        val anchor = runBlocking { requireNotNull(app.libraryEntries.mostRecentListeningAnchor()) }
        assertEquals(bookId, anchor.progress.bookId)
        assertEquals(chapterId, anchor.chapterId)
        val resumed = runBlocking {
            PlaybackResume.resumeMostRecent(
                playerManager = vm.playerManager, libraryEntries = app.libraryEntries,
                playableFor = { app.sourceCatalog.getPlayableChapters(it) }, autoPlay = true
            )
        }
        assertTrue("Cold resume did not find the persisted fixture", resumed)
        var firstPosition: Long? = null
        rule.waitUntil(30_000L) {
            firstPosition = enginePosition(vm)
            firstPosition != null
        }
        val resumedMs = requireNotNull(firstPosition)
        val state = vm.playerState.value
        assertEquals(bookId, state.currentBook?.id)
        assertEquals(chapterId, state.chapters.getOrNull(state.currentChapterIndex)?.id)
        assertTrue("Unexpected first position $resumedMs for saved $savedMs",
            resumedMs in (savedMs - 2_000L)..(savedMs + 5_000L))
        Log.i("ColdResume", "verified id=$id savedMs=$savedMs resumedMs=$resumedMs pid=${Process.myPid()}")
    }

    private fun enginePosition(vm: MainViewModel): Long? {
        var position: Long? = null
        rule.runOnUiThread {
            val engine = vm.playerManager.player
            if (engine.isPlaying) {
                check(engine.playbackParameters.speed == 1f) { "Fixture must play at 1x" }
                position = engine.currentPosition
            }
        }
        return position
    }

    private fun writeSilentWav(file: File) {
        val sampleRate = 16_000
        val dataBytes = sampleRate * 2 * 60
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + dataBytes)
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
            .putShort(1.toShort()).putShort(1.toShort()).putInt(sampleRate).putInt(sampleRate * 2)
            .putShort(2.toShort()).putShort(16.toShort())
            .put("data".toByteArray(Charsets.US_ASCII)).putInt(dataBytes).array()
        file.outputStream().use { output ->
            output.write(header)
            val silentSecond = ByteArray(sampleRate * 2)
            repeat(60) { output.write(silentSecond) }
        }
    }
}
