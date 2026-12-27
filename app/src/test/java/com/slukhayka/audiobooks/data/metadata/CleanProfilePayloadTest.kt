package com.slukhayka.audiobooks.data.metadata

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class CleanProfilePayloadTest {
    @Test fun `empty and obvious error documents are unavailable`() {
        listOf("", "   ", "<!DOCTYPE html><html>", "  <html>", "{\"error\":\"denied\"}", "[]", "<?xml version='1.0'?>").forEach {
            assertFalse(cleanProfilePayloadPresent(ByteArrayInputStream(it.toByteArray())))
        }
    }

    @Test fun `common media headers remain transport candidates`() {
        listOf("ID3", "OggS", "fLaC", "RIFF", "#EXTM3U").forEach {
            assertTrue(cleanProfilePayloadPresent(ByteArrayInputStream(it.toByteArray())))
        }
        assertTrue(cleanProfilePayloadPresent(ByteArrayInputStream(byteArrayOf(0xff.toByte(), 0xfb.toByte()))))
    }

    @Test fun `read failure is unavailable`() {
        assertFalse(cleanProfilePayloadPresent(object : InputStream() {
            override fun read(): Int = throw IOException("unreadable")
        }))
    }

    @Test fun `probe reads at most its bounded prefix`() {
        val stream = object : InputStream() {
            var reads = 0
            override fun read(): Int {
                check(reads++ < 512)
                return 0xff
            }
        }
        assertTrue(cleanProfilePayloadPresent(stream))
        org.junit.Assert.assertEquals(512, stream.reads)
    }
}
