package com.slukhayka.audiobooks.data.imports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #1230 — the shared local-access recovery seam. These tests pin the door
 * order (files/folders before the network) and the identity rule (exact bytes
 * only; a name or a count never proves the same rendition).
 */
class LocalAccessRecoveryTest {

    private fun localUnreadable(hasKnownFolder: Boolean = true) = LocalAccessRecovery.State(
        localBook = true,
        hasKnownFolder = hasKnownFolder,
        localFilesUnreadable = true,
        otherPlayableSource = false
    )

    // --- #1185/T2: a by-reference address is healthy only while it opens ---

    private fun stateOf(
        tracks: List<LocalAccessRecovery.LocalTrackAddress>,
        isLocalFileReady: (String?) -> Boolean = { false },
        isDocumentReadable: (String) -> Boolean = { true }
    ) = LocalAccessRecovery.stateOf(
        localBook = true,
        hasKnownFolder = true,
        localTracks = tracks,
        isLocalFileReady = isLocalFileReady,
        isDocumentReadable = isDocumentReadable,
        otherPlayableSource = false
    )

    @Test
    fun `an unavailable local source with no tracks still offers recovery`() {
        assertTrue(stateOf(emptyList()).recoverable)
    }

    @Test
    fun `an unverified HTTP alternative does not hide local recovery offline`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = true,
            localTracks = listOf(LocalAccessRecovery.LocalTrackAddress(null, "content://revoked/01")),
            isLocalFileReady = { false },
            isDocumentReadable = { false },
            alternativeSources = listOf(listOf(LocalAccessRecovery.LocalTrackAddress(null, "https://source/01.mp3")))
        )

        assertTrue(state.recoverable)
        assertFalse(state.otherPlayableSource)
        assertEquals(LocalAccessRecovery.Action.RESELECT_FILE, state.actions().first())
    }

    @Test
    fun `a complete readable alternative keeps recovery out of the way offline`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = true,
            localTracks = listOf(LocalAccessRecovery.LocalTrackAddress(null, "content://revoked/01")),
            isLocalFileReady = { it == "/cache/01.mp3" },
            isDocumentReadable = { it == "content://alternative/02" },
            alternativeSources = listOf(listOf(
                LocalAccessRecovery.LocalTrackAddress("/cache/01.mp3", "https://source/01.mp3"),
                LocalAccessRecovery.LocalTrackAddress(null, "content://alternative/02")
            ))
        )

        assertTrue(state.otherPlayableSource)
        assertFalse(state.recoverable)
    }

    @Test
    fun `a partially cached alternative still offers local recovery`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = true,
            localTracks = emptyList(),
            isLocalFileReady = { it == "/cache/01.mp3" },
            isDocumentReadable = { false },
            alternativeSources = listOf(listOf(
                LocalAccessRecovery.LocalTrackAddress("/cache/01.mp3", "https://source/01.mp3"),
                LocalAccessRecovery.LocalTrackAddress(null, "https://source/02.mp3")
            ))
        )

        assertTrue(state.recoverable)
        assertFalse(state.otherPlayableSource)
    }

    @Test
    fun `readable tracks in separate incomplete sources do not hide recovery`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = true,
            localTracks = emptyList(),
            isLocalFileReady = { it == "/cache/a01.mp3" || it == "/cache/b02.mp3" },
            isDocumentReadable = { false },
            alternativeSources = listOf(
                listOf(
                    LocalAccessRecovery.LocalTrackAddress("/cache/a01.mp3", "https://a/01.mp3"),
                    LocalAccessRecovery.LocalTrackAddress(null, "https://a/02.mp3")
                ),
                listOf(
                    LocalAccessRecovery.LocalTrackAddress(null, "https://b/01.mp3"),
                    LocalAccessRecovery.LocalTrackAddress("/cache/b02.mp3", "https://b/02.mp3")
                )
            )
        )

        assertTrue(state.recoverable)
        assertFalse(state.otherPlayableSource)
    }

    @Test
    fun `one complete source hides recovery even when another is incomplete`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = true,
            localTracks = emptyList(),
            isLocalFileReady = { it == "/cache/complete.mp3" },
            isDocumentReadable = { false },
            alternativeSources = listOf(
                listOf(LocalAccessRecovery.LocalTrackAddress(null, "https://partial/01.mp3")),
                listOf(LocalAccessRecovery.LocalTrackAddress("/cache/complete.mp3", "https://complete/01.mp3"))
            )
        )

        assertFalse(state.recoverable)
        assertTrue(state.otherPlayableSource)
    }

    @Test
    fun `an empty alternative source does not hide recovery`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = true,
            localTracks = emptyList(),
            isLocalFileReady = { true },
            isDocumentReadable = { true },
            alternativeSources = listOf(emptyList())
        )

        assertTrue(state.recoverable)
        assertFalse(state.otherPlayableSource)
    }

    @Test
    fun `a verified playable remote alternative keeps recovery out of the way`() {
        val state = LocalAccessRecovery.stateOf(
            localBook = true,
            hasKnownFolder = false,
            localTracks = emptyList(),
            isLocalFileReady = { false },
            isDocumentReadable = { false },
            otherPlayableSource = true
        )

        assertFalse(state.recoverable)
    }

    @Test
    fun `a readable document keeps a by-reference book healthy`() {
        val state = stateOf(
            listOf(LocalAccessRecovery.LocalTrackAddress(null, "content://tree/books/01.mp3"))
        )

        assertFalse(state.localFilesUnreadable)
        assertFalse(state.recoverable)
        assertTrue(state.actions().isEmpty())
    }

    @Test
    fun `a revoked grant turns a by-reference book into a recoverable one`() {
        val state = stateOf(
            listOf(LocalAccessRecovery.LocalTrackAddress(null, "content://tree/books/01.mp3")),
            isDocumentReadable = { false }
        )

        assertTrue("відкликана грамота — це нечитабельне аудіо", state.localFilesUnreadable)
        assertTrue(state.recoverable)
        assertEquals(
            listOf(
                LocalAccessRecovery.Action.RESELECT_FILE,
                LocalAccessRecovery.Action.RESELECT_FOLDER,
                LocalAccessRecovery.Action.RESCAN_KNOWN_FOLDER,
                LocalAccessRecovery.Action.SOURCE_WATCH
            ),
            state.actions()
        )
    }

    @Test
    fun `a ready copied file keeps the book healthy without any document`() {
        val state = stateOf(
            listOf(LocalAccessRecovery.LocalTrackAddress("/data/books/01.mp3", "/data/books/01.mp3")),
            isLocalFileReady = { it != null },
            isDocumentReadable = { false }
        )

        assertFalse(state.localFilesUnreadable)
    }

    @Test
    fun `a missing file with no document address is unreadable`() {
        val state = stateOf(
            listOf(LocalAccessRecovery.LocalTrackAddress("/gone/01.mp3", "/gone/01.mp3")),
            isLocalFileReady = { false },
            isDocumentReadable = { false }
        )

        assertTrue(state.localFilesUnreadable)
    }

    @Test
    fun `file and folder doors come before the network`() {
        assertEquals(
            listOf(
                LocalAccessRecovery.Action.RESELECT_FILE,
                LocalAccessRecovery.Action.RESELECT_FOLDER,
                LocalAccessRecovery.Action.RESCAN_KNOWN_FOLDER,
                LocalAccessRecovery.Action.SOURCE_WATCH
            ),
            localUnreadable().actions()
        )
    }

    @Test
    fun `rescan is absent without a remembered folder but the network stays last`() {
        assertEquals(
            listOf(
                LocalAccessRecovery.Action.RESELECT_FILE,
                LocalAccessRecovery.Action.RESELECT_FOLDER,
                LocalAccessRecovery.Action.SOURCE_WATCH
            ),
            localUnreadable(hasKnownFolder = false).actions()
        )
    }

    @Test
    fun `a readable local book has no recovery panel`() {
        val healthy = localUnreadable().copy(localFilesUnreadable = false)
        assertFalse(healthy.recoverable)
        assertTrue(healthy.actions().isEmpty())
    }

    @Test
    fun `a playable other source keeps recovery out of the way`() {
        val remote = localUnreadable().copy(otherPlayableSource = true)
        assertFalse(remote.recoverable)
        assertTrue(remote.actions().isEmpty())
    }

    @Test
    fun `a streamed book is not a local-access failure`() {
        val streamed = localUnreadable().copy(localBook = false)
        assertFalse(streamed.recoverable)
        assertTrue(streamed.actions().isEmpty())
    }

    @Test
    fun `exact bytes relink the track with the same hash`() {
        val stored = listOf(
            LocalAccessRecovery.StoredTrack(trackIndex = 0, contentHash = "aaa"),
            LocalAccessRecovery.StoredTrack(trackIndex = 1, contentHash = "bbb")
        )
        val picked = listOf(
            // The name deliberately differs: file names are never identity.
            LocalAccessRecovery.PickedFile("renamed-01.mp3", "bbb", "content://tree/doc-2")
        )

        val plan = LocalAccessRecovery.match(stored, picked)

        assertTrue(plan.identityProven)
        assertEquals(listOf(1), plan.relinks.map { it.trackIndex })
        assertEquals("content://tree/doc-2", plan.relinks.single().picked.locator)
        assertTrue(plan.unprovenFiles.isEmpty())
    }

    @Test
    fun `a file with the same name but different bytes proves nothing`() {
        val stored = listOf(LocalAccessRecovery.StoredTrack(0, "aaa"))
        val picked = listOf(LocalAccessRecovery.PickedFile("chapter-01.mp3", "zzz"))

        val plan = LocalAccessRecovery.match(stored, picked)

        assertFalse(plan.identityProven)
        assertTrue(plan.relinks.isEmpty())
        assertEquals(1, plan.unprovenFiles.size)
    }

    @Test
    fun `an absent stored hash is never matched`() {
        val stored = listOf(
            LocalAccessRecovery.StoredTrack(0, null),
            LocalAccessRecovery.StoredTrack(1, "")
        )
        val picked = listOf(LocalAccessRecovery.PickedFile("chapter-01.mp3", "aaa"))

        val plan = LocalAccessRecovery.match(stored, picked)

        assertFalse(plan.identityProven)
        assertTrue(plan.relinks.isEmpty())
        assertEquals(1, plan.unprovenFiles.size)
    }

    @Test
    fun `unknown files are reported but never silently imported`() {
        val stored = listOf(LocalAccessRecovery.StoredTrack(0, "aaa"))
        val picked = listOf(
            LocalAccessRecovery.PickedFile("01.mp3", "aaa"),
            LocalAccessRecovery.PickedFile("02.mp3", "bbb"),
            LocalAccessRecovery.PickedFile("03.mp3", "ccc")
        )

        val plan = LocalAccessRecovery.match(stored, picked)

        assertTrue(plan.identityProven)
        assertEquals(1, plan.relinks.size)
        assertEquals(listOf("02.mp3", "03.mp3"), plan.unprovenFiles.map { it.fileName })
    }

    @Test
    fun `duplicate stored hashes relink each track to the same exact file`() {
        val stored = listOf(
            LocalAccessRecovery.StoredTrack(0, "same"),
            LocalAccessRecovery.StoredTrack(1, "same")
        )
        val picked = listOf(LocalAccessRecovery.PickedFile("one.mp3", "same"))

        val plan = LocalAccessRecovery.match(stored, picked)

        assertEquals(listOf(0, 1), plan.relinks.map { it.trackIndex })
        assertTrue(plan.relinks.all { it.picked.fileName == "one.mp3" })
    }

    @Test
    fun `a stale copied file stays healthy while the document address still opens`() {
        // AC-2 — a by-reference track may keep a dead copy path beside its SAF
        // address; the address that still opens is what decides readability.
        val state = stateOf(
            listOf(
                LocalAccessRecovery.LocalTrackAddress(
                    localFilePath = "/gone/01.mp3",
                    url = "content://tree/books/01.mp3"
                )
            ),
            isLocalFileReady = { false },
            isDocumentReadable = { true }
        )

        assertFalse(state.localFilesUnreadable)
        assertTrue(state.actions().isEmpty())
    }

    @Test
    fun `one unreadable track among healthy files still opens the recovery panel`() {
        // AC-2 — one dead chapter is enough: the book cannot play to the end,
        // so the panel must not hide behind the chapters that still open.
        val state = stateOf(
            listOf(
                LocalAccessRecovery.LocalTrackAddress("/books/01.mp3", "/books/01.mp3"),
                LocalAccessRecovery.LocalTrackAddress("/gone/02.mp3", "/gone/02.mp3")
            ),
            isLocalFileReady = { it == "/books/01.mp3" },
            isDocumentReadable = { false }
        )

        assertTrue(state.recoverable)
        assertEquals(LocalAccessRecovery.Action.SOURCE_WATCH, state.actions().last())
    }

    @Test
    fun `a picked file outside the stored tracks is never paired with any track`() {
        // AC-5 — the match plan can only pair stored tracks: an extra folder
        // file is reported, never turned into a new chapter or card.
        val stored = listOf(LocalAccessRecovery.StoredTrack(trackIndex = 7, contentHash = "aaa"))
        val picked = listOf(
            LocalAccessRecovery.PickedFile("01.mp3", "aaa", "content://tree/01"),
            LocalAccessRecovery.PickedFile("09.mp3", "zzz", "content://tree/09")
        )

        val plan = LocalAccessRecovery.match(stored, picked)

        assertEquals(listOf(7), plan.relinks.map { it.trackIndex })
        assertEquals(listOf("09.mp3"), plan.unprovenFiles.map { it.fileName })
    }
}
