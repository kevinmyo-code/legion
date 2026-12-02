package com.kevin.legion.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as the engine's `tests/test_write_intent.py`: a second copy is only safe if pinned. */
class WriteIntentTest {

    @Test
    fun `his plain requests for a change are asks`() {
        listOf(
            "add milk to my list",
            "Search the invented fair and add it to my calendar.",
            "please delete the dentist on Friday",
            "Could you please rename the garage to Shop?",
            "remove eggs from the groceries",
            "mark the essay done",
            "remind me to call the plumber tomorrow",
            "look it up, then put it on my to-do list",
            "remember that I like oat milk",
            "can you move the meeting to Thursday",
            "Okay, set a reminder for noon",
        ).forEach { assertEquals(it, true, WriteIntent.asksForChange(it)) }
    }

    @Test
    fun `questions, reads, blanks and unreadable languages are not asks`() {
        listOf(
            "what's on my list",
            "search for how to delete a file",
            "tell me about adding fractions",
            "search the invented museum hours",
            "when does the invented fair open?",
            "",
            null,
            "   ",
            "a\u00f1ade leche a mi lista",
        ).forEach { assertEquals(it, false, WriteIntent.asksForChange(it)) }
    }

    @Test
    fun `known misses are pinned, not fixed`() {
        assertEquals(false, WriteIntent.asksForChange("milk on my list please"))
        assertEquals(false, WriteIntent.asksForChange("the dentist should go on Friday instead"))
        assertEquals(true, WriteIntent.asksForChange("add up these numbers for me"))
        assertEquals(true, WriteIntent.asksForChange("search how much it costs and save me the trouble of reading it"))
    }
}
