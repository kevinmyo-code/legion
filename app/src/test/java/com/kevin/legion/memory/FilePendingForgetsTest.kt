package com.kevin.legion.memory

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #559: a queued forget survives a kill during the write (made-up ids only). */
class FilePendingForgetsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun queue() = FilePendingForgets(File(tmp.root, "pending.txt"))

    @Test
    fun `ids added survive a restart and remove takes only that id`() = runBlocking {
        val first = queue()
        assertTrue(first.add("a"))
        assertTrue(first.add("b"))
        first.remove("a")
        assertEquals(setOf("b"), queue().ids())
    }

    @Test
    fun `a failed write leaves the earlier ids exactly as they were`() = runBlocking {
        val q = queue()
        assertTrue(q.add("a"))
        assertTrue(q.add("b"))
        // The temp name is taken by a directory: the new list cannot be written. The old file is
        // never touched first, so both earlier ids are still there and the caller is told false.
        assertTrue(File(tmp.root, "pending.txt.tmp").mkdir())
        assertFalse(q.add("c"))
        assertEquals(setOf("a", "b"), queue().ids())
    }

    @Test
    fun `a stale temp file from an earlier kill is replaced and never read as the queue`() = runBlocking {
        val q = queue()
        assertTrue(q.add("a"))
        File(tmp.root, "pending.txt.tmp").writeText("half-writ")
        assertEquals(setOf("a"), queue().ids())
        assertTrue(q.add("b"))
        assertEquals(setOf("a", "b"), queue().ids())
        assertFalse(File(tmp.root, "pending.txt.tmp").exists())
    }
}
