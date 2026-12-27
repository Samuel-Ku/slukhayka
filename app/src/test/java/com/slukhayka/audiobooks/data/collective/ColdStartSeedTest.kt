package com.slukhayka.audiobooks.data.collective

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #532 — the once-per-install rule: a clean start seeds the local catalogue,
 * every later launch is a no-op, and a failing import never hangs the start.
 */
class ColdStartSeedTest {

    private val entry = CollectiveCardPublication(
        sourceId = "soundbooks",
        sourceUrl = "https://sound-books.net/zarubizhna-literatura/2851-temna-materiia.html",
        title = "Темна матерія",
        author = "Блейк Крауч",
        language = "uk",
        observedAt = 1L
    )

    @Test
    fun `a clean install seeds once and never again`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        var applies = 0
        val seed = ColdStartSeed(CatalogSeedImporter { applies++; true }, listOf(entry), flag)

        assertTrue("the first launch seeds", seed.runOnce())
        assertEquals(1, applies)
        assertTrue(flag.isDone())

        assertFalse("every later launch is a no-op", seed.runOnce())
        assertEquals("the seed is not re-applied", 1, applies)
    }

    @Test
    fun `an empty seed is a failure, not a finished start`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        val seed = ColdStartSeed(CatalogSeedImporter { true }, emptyList(), flag)

        assertFalse(seed.runOnce())
        // The bundled asset is never legitimately empty, so emptiness means the
        // read failed — marking it done would disable the cold start forever.
        assertFalse("a failed seed must retry on the next launch", flag.isDone())
    }

    @Test
    fun `an exceptional import retries on the next launch`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        var attempts = 0
        val seed = ColdStartSeed(CatalogSeedImporter {
            attempts++
            if (attempts == 1) throw IllegalStateException("database unavailable")
            true
        }, listOf(entry), flag)

        assertFalse("nothing landed", seed.runOnce())
        assertFalse("a failed import must retry", flag.isDone())
        assertTrue("the next launch imports after recovery", seed.runOnce())
        assertTrue(flag.isDone())
        assertFalse(seed.runOnce())
        assertEquals(2, attempts)
    }

    @Test
    fun `refused and duplicate entries finish without repeated imports`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        var attempts = 0
        val seed = ColdStartSeed(CatalogSeedImporter { attempts++; false }, listOf(entry), flag)

        assertFalse(seed.runOnce())
        assertTrue("a deliberate refusal consumes the seed", flag.isDone())
        assertFalse(seed.runOnce())
        assertEquals(1, attempts)
    }

    @Test
    fun `a partial failure retries missing entries without duplicating accepted entries`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        val second = entry.copy(sourceUrl = entry.sourceUrl + "?second")
        val applied = mutableSetOf<String>()
        var failed = false
        val seed = ColdStartSeed(CatalogSeedImporter {
            if (it == second && !failed) {
                failed = true
                throw IllegalStateException("database unavailable")
            }
            applied.add(it.sourceUrl)
        }, listOf(entry, second), flag)

        assertTrue("the successful entry is reported even when another fails", seed.runOnce())
        assertFalse(flag.isDone())
        assertEquals(setOf(entry.sourceUrl), applied)
        assertTrue(seed.runOnce())
        assertEquals(setOf(entry.sourceUrl, second.sourceUrl), applied)
        assertTrue(flag.isDone())
        assertFalse(seed.runOnce())
    }

    @Test
    fun `the flag and the seed loader run off the caller thread`() = runBlocking {
        val caller = Thread.currentThread()
        val threads = mutableListOf<Thread>()
        val flag = object : ColdStartSeedFlag {
            override fun isDone(): Boolean {
                threads += Thread.currentThread()
                return false
            }

            override fun markDone() {
                threads += Thread.currentThread()
            }
        }
        val seed = ColdStartSeed(
            CatalogSeedImporter { true },
            {
                threads += Thread.currentThread()
                listOf(entry)
            },
            flag
        )

        assertTrue(seed.runOnce())
        assertEquals(3, threads.size)
        assertTrue(
            "#1723: the flag and asset parse must not touch the caller (main) thread",
            threads.all { it !== caller }
        )
    }

    @Test
    fun `two concurrent callers still import once`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        var applies = 0
        val seed = ColdStartSeed(
            CatalogSeedImporter {
                delay(50)
                applies++
                true
            },
            listOf(entry),
            flag
        )

        val first = async(Dispatchers.Default) { seed.runOnce() }
        val second = async(Dispatchers.Default) { seed.runOnce() }
        val results = listOf(first.await(), second.await())

        assertEquals("the mutex serialises the whole run", 1, applies)
        assertEquals("exactly one caller reports the seed", 1, results.count { it })
    }

    @Test
    fun `cancellation is never swallowed by the seed`() = runBlocking {
        val flag = InMemoryColdStartSeedFlag()
        val seed = ColdStartSeed(
            CatalogSeedImporter { throw kotlinx.coroutines.CancellationException("scoped away") },
            listOf(entry),
            flag
        )

        var cancelled = false
        try {
            seed.runOnce()
        } catch (expected: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }

        assertTrue("cancellation propagates", cancelled)
        assertFalse("a cancelled start may retry later", flag.isDone())
    }
}
