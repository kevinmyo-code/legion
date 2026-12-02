package com.kevin.legion.memory

import com.kevin.legion.memory.FakeMemberMemoryBackend.Companion.HOUR
import com.kevin.legion.memory.FakeMemberMemoryBackend.Companion.NOW
import com.kevin.legion.memory.FakeMemberMemoryBackend.Companion.memory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * memory-and-vault ticket 09: the phone reads and writes memory on the engine, keeps a whole-list
 * cache, answers offline from that cache and says so, and refuses writes offline in words.
 */
class MemoryControllerTest {

    private val offline = MemoryOutcome.Unreachable("No engine address saved on this device yet - nothing was sent.")

    private fun controller(backend: FakeMemberMemoryBackend, cache: MemoryCache = InMemoryMemoryCache()) =
        MemoryController(backend, cache, now = { NOW })

    @Test
    fun `recall online is the engine's answer, not the cache`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "Jeep needs an LS swap eventually")))
        val outcome = controller(backend).recall("jeep swap")
        val read = (outcome as MemoryOutcome.Ok).value
        assertFalse(read.fromCache)
        assertEquals(listOf("a"), read.memories.map { it.id })
        assertEquals(listOf("recall:jeep swap"), backend.calls)
    }

    @Test
    fun `recall offline answers from the cache and says it is the phone's copy`() = runBlocking {
        val backend = FakeMemberMemoryBackend(
            mutableListOf(memory("a", "Jeep needs an LS swap"), memory("b", "Likes flat whites")),
        )
        val cache = InMemoryMemoryCache()
        val c = controller(backend, cache)
        c.refresh()
        backend.failWith = offline
        val read = (c.recall("coffee flat whites") as MemoryOutcome.Ok).value
        assertTrue(read.fromCache)
        assertEquals(listOf("b"), read.memories.map { it.id })
        assertEquals(NOW, read.cachedAtMs)
        assertTrue(MemoryWording.cachedNote(read).contains("phone's copy"))
    }

    @Test
    fun `recall offline with no cache is unreachable, never an empty answer`() = runBlocking {
        val backend = FakeMemberMemoryBackend().apply { failWith = offline }
        val outcome = controller(backend).recall("anything")
        assertTrue(outcome is MemoryOutcome.Unreachable)
        assertTrue((outcome as MemoryOutcome.Unreachable).sentence.contains("no copy"))
    }

    @Test
    fun `a refusal is not answered from the cache`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "x")))
        val c = controller(backend)
        c.refresh()
        backend.failWith = MemoryOutcome.Refused("Nothing was read or written. This is a recruiter's demo visit.", 403)
        assertTrue(c.recall("x") is MemoryOutcome.Refused)
    }

    @Test
    fun `the cache is replaced whole, so a hard delete elsewhere disappears from it`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one"), memory("b", "two")))
        val cache = InMemoryMemoryCache()
        val c = controller(backend, cache)
        c.refresh()
        assertEquals(setOf("a", "b"), cache.read()!!.memories.map { it.id }.toSet())
        backend.store.removeAll { it.id == "a" } // forgotten on the web, no tombstone
        c.refresh()
        assertEquals(listOf("b"), cache.read()!!.memories.map { it.id })
    }

    @Test
    fun `remember offline is refused, nothing is queued`() = runBlocking {
        val backend = FakeMemberMemoryBackend().apply { failWith = offline }
        val c = controller(backend)
        val outcome = c.remember("Tire pressure is 35 psi")
        assertTrue(outcome is MemoryOutcome.Unreachable)
        assertTrue(MemoryWording.writeFailed(outcome, "saved").contains("nothing was saved"))
        backend.failWith = null
        c.refresh()
        assertTrue(backend.store.isEmpty())
    }

    @Test
    fun `blank and over-long text are refused before anything is sent`() = runBlocking {
        val backend = FakeMemberMemoryBackend()
        val c = controller(backend)
        assertTrue(c.remember("   ") is MemoryOutcome.Refused)
        assertTrue(c.remember("x".repeat(MemoryController.TEXT_MAX + 1)) is MemoryOutcome.Refused)
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun `remember sends the source and refreshes the cache`() = runBlocking {
        val backend = FakeMemberMemoryBackend()
        val cache = InMemoryMemoryCache()
        val saved = controller(backend, cache).remember("Gym is on Westheimer", shared = true, source = "manual")
        assertTrue(saved is MemoryOutcome.Ok)
        assertEquals("create:manual:true", backend.calls.first())
        assertEquals(listOf("Gym is on Westheimer"), cache.read()!!.memories.map { it.text })
    }

    @Test
    fun `forget is said done only from the engine and the cache loses the row`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one"), memory("b", "two")))
        val cache = InMemoryMemoryCache()
        val c = controller(backend, cache)
        c.refresh()
        assertTrue(c.forget("a") is MemoryOutcome.Ok)
        assertEquals(listOf("b"), cache.read()!!.memories.map { it.id })

        val missing = c.forget("zzz")
        assertTrue(missing is MemoryOutcome.Refused)
        assertTrue(MemoryWording.writeFailed(missing, "deleted").contains("nothing was deleted"))
    }

    private class RecordingCopies : LocalMemoryCopies {
        val removed = mutableListOf<String>()
        override suspend fun remove(text: String) {
            removed += text
        }
    }

    private fun copiesController(
        backend: FakeMemberMemoryBackend,
        cache: MemoryCache,
        pending: PendingForgets,
        copies: LocalMemoryCopies,
    ) = MemoryController(backend, cache, now = { NOW }, pending = pending, local = copies)

    @Test
    fun `forget confirmed by the engine clears the local copies and says deleted`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "Locker code is blue")))
        val cache = InMemoryMemoryCache()
        val copies = RecordingCopies()
        val pending = InMemoryPendingForgets()
        val c = copiesController(backend, cache, pending, copies)
        c.refresh()
        val outcome = c.forget("a") as MemoryOutcome.Ok
        assertEquals(MemoryController.Forgot.DELETED, outcome.value)
        assertEquals(
            "Forgotten. Past chats that mention it stay until you delete them.",
            MemoryWording.forgot(outcome.value),
        )
        assertFalse(MemoryWording.forgot(outcome.value).contains("for good"))
        assertEquals(listOf("Locker code is blue"), copies.removed)
        assertTrue(pending.ids().isEmpty())
    }

    @Test
    fun `forget offline removes it from this phone, queues it, and says the engine has not heard`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "Locker code is blue")))
        val cache = InMemoryMemoryCache()
        val copies = RecordingCopies()
        val pending = InMemoryPendingForgets()
        val c = copiesController(backend, cache, pending, copies)
        c.refresh()
        backend.failWith = offline
        val outcome = c.forget("a") as MemoryOutcome.Ok
        assertEquals(MemoryController.Forgot.QUEUED, outcome.value)
        assertTrue(MemoryWording.forgot(outcome.value).contains("engine has not heard it yet"))
        assertEquals(emptyList<String>(), cache.read()!!.memories.map { it.id })
        assertEquals(listOf("Locker code is blue"), copies.removed)
        assertEquals(setOf("a"), pending.ids())
        // Still offline: nothing reads it back, from the cache or from a recall.
        val read = (c.recall("locker") as MemoryOutcome.Ok).value
        assertTrue(read.memories.isEmpty())
    }

    @Test
    fun `a queued forget is sent on the next refresh and a list that still has it does not bring it back`() =
        runBlocking {
            val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one"), memory("b", "two")))
            val cache = InMemoryMemoryCache()
            val pending = InMemoryPendingForgets()
            val c = copiesController(backend, cache, pending, NoLocalCopies)
            c.refresh()
            backend.failWith = offline
            c.forget("a")
            backend.failWith = null
            c.refresh()
            assertEquals(listOf("b"), backend.store.map { it.id })
            assertEquals(listOf("b"), cache.read()!!.memories.map { it.id })
            assertTrue(pending.ids().isEmpty())
        }

    @Test
    fun `a pending forget the engine cannot take yet is held back from a list that still has it`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        val cache = InMemoryMemoryCache()
        val pending = InMemoryPendingForgets()
        pending.add("a")
        backend.failWritesWith = MemoryOutcome.Unconfirmed("HTTP 200, not the 204 a delete gives.")
        val c = copiesController(backend, cache, pending, NoLocalCopies)
        val listed = (c.refresh() as MemoryOutcome.Ok).value
        assertTrue(listed.isEmpty())
        assertEquals(setOf("a"), pending.ids())
    }

    private suspend fun queuedAfterAnswer(answer: MemoryOutcome<Nothing>?, rows: List<String>): Set<String> {
        val backend = FakeMemberMemoryBackend(rows.map { memory(it, "x") }.toMutableList())
        val pending = InMemoryPendingForgets()
        pending.add("a")
        backend.failWritesWith = answer
        copiesController(backend, InMemoryMemoryCache(), pending, NoLocalCopies).refresh()
        return pending.ids()
    }

    @Test
    fun `a queued forget survives a 503, a 401 and a 403 and is sent again later`() = runBlocking {
        assertEquals(setOf("a"), queuedAfterAnswer(MemoryOutcome.Refused("cold start", 503), listOf("a")))
        assertEquals(setOf("a"), queuedAfterAnswer(MemoryOutcome.Refused("sign in again", 401), listOf("a")))
        assertEquals(setOf("a"), queuedAfterAnswer(MemoryOutcome.Refused("not yours", 403), listOf("a")))
        assertEquals(setOf("a"), queuedAfterAnswer(MemoryOutcome.Refused("no status", 0), listOf("a")))
    }

    @Test
    fun `a queued forget leaves the queue on the engine's 204 and on a 404`() = runBlocking {
        assertEquals(emptySet<String>(), queuedAfterAnswer(null, listOf("a")))
        assertEquals(emptySet<String>(), queuedAfterAnswer(null, emptyList()))
    }

    @Test
    fun `a queued forget the engine refused with 401 is sent after the next sign-in`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "x")))
        val pending = InMemoryPendingForgets()
        pending.add("a")
        backend.failWritesWith = MemoryOutcome.Refused("sign in again", 401)
        val c = copiesController(backend, InMemoryMemoryCache(), pending, NoLocalCopies)
        c.refresh()
        assertEquals(setOf("a"), pending.ids())
        backend.failWritesWith = null
        c.refresh()
        assertTrue(pending.ids().isEmpty())
        assertTrue(backend.store.isEmpty())
    }

    @Test
    fun `forget of a memory the cache has not seen fetches the list first, so its words are cleared`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "Locker code is blue")))
        val copies = RecordingCopies()
        val c = copiesController(backend, InMemoryMemoryCache(), InMemoryPendingForgets(), copies)
        val result = (c.forget("a") as MemoryOutcome.Ok).value
        assertEquals(MemoryController.Forgot.DELETED, result)
        assertEquals(listOf("Locker code is blue"), copies.removed)
    }

    @Test
    fun `forget with no copy of its words in the phone's list says so`() = runBlocking {
        val fake = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        // An older version the engine's default list leaves out: deletable, but not in the list.
        val hidden = object : MemberMemoryBackend by fake {
            override suspend fun list(limit: Int): MemoryOutcome<List<MemberMemory>> = MemoryOutcome.Ok(emptyList())
        }
        val pending = InMemoryPendingForgets()
        val c = MemoryController(hidden, InMemoryMemoryCache(), now = { NOW }, pending = pending)
        fake.failWritesWith = offline
        val offlineUnseen = (c.forget("a") as MemoryOutcome.Ok).value
        assertEquals(MemoryController.Forgot.QUEUED_UNSEEN, offlineUnseen)
        assertTrue(MemoryWording.forgot(offlineUnseen).contains("could not clear any words"))
        fake.failWritesWith = null
        fake.store += memory("b", "two")
        val onlineUnseen = (c.forget("b") as MemoryOutcome.Ok).value
        assertEquals(MemoryController.Forgot.DELETED_UNSEEN, onlineUnseen)
    }

    @Test
    fun `forget the engine answers oddly is queued and says it cannot tell`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        val cache = InMemoryMemoryCache()
        val pending = InMemoryPendingForgets()
        val c = copiesController(backend, cache, pending, NoLocalCopies)
        c.refresh()
        backend.failWritesWith = MemoryOutcome.Unconfirmed("HTTP 200, not the 204 a delete gives.")
        val result = (c.forget("a") as MemoryOutcome.Ok).value
        assertEquals(MemoryController.Forgot.QUEUED_UNCONFIRMED, result)
        assertTrue(MemoryWording.forgot(result).contains("can't say"))
        assertEquals(setOf("a"), pending.ids())
    }

    @Test
    fun `forget refused by the engine changes nothing`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        val cache = InMemoryMemoryCache()
        val copies = RecordingCopies()
        val pending = InMemoryPendingForgets()
        val c = copiesController(backend, cache, pending, copies)
        c.refresh()
        backend.failWritesWith = MemoryOutcome.Refused("Only the person it is about may delete it.", 403)
        assertTrue(c.forget("a") is MemoryOutcome.Refused)
        assertEquals(listOf("a"), cache.read()!!.memories.map { it.id })
        assertTrue(copies.removed.isEmpty())
        assertTrue(pending.ids().isEmpty())
    }

    @Test
    fun `forget whose queue cannot be saved says the engine may still hold it`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        val cache = InMemoryMemoryCache()
        val broken = object : PendingForgets by InMemoryPendingForgets() {
            override suspend fun add(id: String) = false
        }
        val c = copiesController(backend, cache, broken, NoLocalCopies)
        c.refresh()
        backend.failWith = offline
        val result = (c.forget("a") as MemoryOutcome.Ok).value
        assertEquals(MemoryController.Forgot.NOT_QUEUED, result)
        assertTrue(MemoryWording.forgot(result).contains("may still hold it"))
    }

    @Test
    fun `only a memory about you can be shared or made private`() = runBlocking {
        val theirs = memory("a", "Mia's birthday is in May", aboutYou = false, shared = true)
        val backend = FakeMemberMemoryBackend(mutableListOf(theirs))
        val c = controller(backend)
        assertTrue(c.setShared(backend.store[0], shared = false) is MemoryOutcome.Refused)
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun `the vault filter's refusal is said as belonging in the ID vault`() {
        val refused = MemoryOutcome.Refused(
            "Nothing was saved. That looks like an identity or bank number (a passport, NRIC, SSN, A-number or " +
                "account number), and those are never kept in memory: they belong in the ID vault on the phone, " +
                "behind the fingerprint.",
            400,
        )
        assertEquals(MemoryWording.VAULT_REDIRECT, MemoryWording.writeFailed(refused, "saved"))
        assertTrue(MemoryWording.VAULT_REDIRECT.contains("belongs in the ID vault"))
    }

    @Test
    fun `continuity ranks the engine's list on the phone and never recalls, so nothing is rehearsed`() = runBlocking {
        val backend = FakeMemberMemoryBackend(
            mutableListOf(
                memory("old", "Old trivia", importance = 1, decayClass = "episodic", createdAtMs = NOW - 500 * HOUR),
                memory("big", "Wife is Mia", importance = 9),
            ),
        )
        val picked = controller(backend).continuity(limit = 1)
        assertEquals(listOf("big"), picked.map { it.id })
        assertTrue(backend.calls.none { it.startsWith("recall") })
    }

    @Test
    fun `continuity with the engine down uses the cache it has`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        val cache = InMemoryMemoryCache()
        controller(backend, cache).refresh()
        backend.failWith = offline
        val later = MemoryController(backend, cache, now = { NOW + 3_600_000L })
        assertEquals(listOf("a"), later.continuity().map { it.id })
    }

    @Test
    fun `a distilled memory says it came from a conversation`() {
        val m = memory("a", "x", source = "consolidation", fromConversation = "log-1")
        assertTrue(MemoryWording.origin(m).startsWith("from a conversation on "))
        assertNull(memory("b", "y").fromConversation)
    }

    @Test
    fun `refreshIfStale skips a fresh cache and refreshes a stale one`() = runBlocking {
        val backend = FakeMemberMemoryBackend(mutableListOf(memory("a", "one")))
        val cache = InMemoryMemoryCache()
        controller(backend, cache).refreshIfStale()
        assertEquals(listOf("list"), backend.calls)
        controller(backend, cache).refreshIfStale()
        assertEquals(1, backend.calls.size)
        MemoryController(backend, cache, now = { NOW + 6 * 60_000L }).refreshIfStale()
        assertEquals(2, backend.calls.size)
    }

    @Test
    fun `the file cache round-trips and is replaced whole`() = runBlocking {
        val file = java.io.File.createTempFile("memcache", ".json").apply { delete() }
        val cache = FileMemoryCache(file)
        assertNull(cache.read())
        cache.replace(listOf(memory("a", "one", fromConversation = "c1"), memory("b", "two")), NOW)
        assertEquals(listOf("a", "b"), cache.read()!!.memories.map { it.id })
        assertEquals("c1", cache.read()!!.memories.first().fromConversation)
        cache.remove("a")
        assertEquals(listOf("b"), cache.read()!!.memories.map { it.id })
        cache.replace(emptyList(), NOW + 1)
        assertEquals(0, cache.read()!!.memories.size)
        file.writeText("not json")
        assertNull(cache.read())
        file.delete()
        Unit
    }
}
