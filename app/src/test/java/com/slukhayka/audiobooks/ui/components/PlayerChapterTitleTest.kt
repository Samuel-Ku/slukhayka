package com.slukhayka.audiobooks.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerChapterTitleTest {
    @Test
    fun onlyBareTrackIdentifiersNeedTheLocalizedOrdinal() {
        for (raw in listOf(null, " ", "Track_01_00", "TRACK-02-01.mp3", "Track 03", "track04.m4a")) {
            assertNull(raw, readableChapterTitle(raw))
        }
        for (title in listOf("Початок", "Track 1 — Ніч", "Track_01_00_Intro", "1984", "Track of the Moon")) {
            assertEquals(title, readableChapterTitle(title))
        }
    }
}
