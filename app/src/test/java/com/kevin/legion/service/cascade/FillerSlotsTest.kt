package com.kevin.legion.service.cascade

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [FillerSlots] (#521 review r2): at most four fillers a turn, however many decide at once. */
class FillerSlotsTest {

    @Test
    fun `four slots a turn, then none, and a new turn has four again`() {
        val slots = FillerSlots()
        repeat(FillerTiming.MAX_PER_TURN) { assertNotNull(slots.take()) }
        assertNull("no fifth filler", slots.take())
        assertEquals(FillerTiming.MAX_PER_TURN, slots.count)
        slots.newTurn()
        assertEquals(0, slots.count)
        assertNotNull(slots.take())
    }

    @Test
    fun `a wait line and a task line deciding at once never make a fifth`() {
        // Review r2 finding 5: the task line checked the count, the wait lines filled the turn, and
        // the task line counted itself when it started. Here every caller races for the last slots.
        repeat(200) {
            val slots = FillerSlots()
            repeat(FillerTiming.MAX_PER_TURN - 1) { slots.take() }
            val got = AtomicInteger()
            val callers = 8
            val go = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(callers)
            repeat(callers) {
                pool.execute {
                    go.await()
                    if (slots.take() != null) got.incrementAndGet()
                }
            }
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals("exactly one of them took the last slot", 1, got.get())
            assertEquals(FillerTiming.MAX_PER_TURN, slots.count)
        }
    }

    @Test
    fun `a task line that never played gives its slot back, but only in its own turn`() {
        val slots = FillerSlots()
        repeat(FillerTiming.MAX_PER_TURN - 1) { slots.take() }
        val task = checkNotNull(slots.take())
        assertNull(slots.take())
        // Dropped unheard: a wait line may have the slot.
        slots.giveBack(task)
        assertNotNull(slots.take())
        // A drop that lands after his next turn began frees nothing in that turn.
        val late = checkNotNull(slots.also { it.newTurn() }.take())
        slots.newTurn()
        repeat(FillerTiming.MAX_PER_TURN) { slots.take() }
        slots.giveBack(late)
        assertNull("the stale slot made no room", slots.take())
        assertEquals(FillerTiming.MAX_PER_TURN, slots.count)
    }

    @Test
    fun `wait and task lines count as holding lines, the acknowledgement does not`() {
        val slots = FillerSlots()
        slots.take(holding = false)
        assertEquals(0, slots.holding)
        val task = checkNotNull(slots.take())
        slots.take()
        assertEquals(2, slots.holding)
        // A task line dropped unheard: the next holding line is spaced as if it never was.
        slots.giveBack(task)
        assertEquals(1, slots.holding)
        slots.newTurn()
        assertEquals(0, slots.holding)
    }
}
