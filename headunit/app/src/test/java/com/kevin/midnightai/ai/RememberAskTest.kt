package com.kevin.midnightai.ai

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #454: "remember that X" is read off the driver's own words in code, never chosen by the
 * model. The same cases as the phone's `RememberAskTest`, so Moose and Alfred save the same asks.
 */
class RememberAskTest {

    private fun kept(words: String) = RememberAsk.facts(words)

    @Test
    fun `an ask at the start keeps the fact in his words`() {
        assertEquals(
            listOf("The spare key is in the blue tin"),
            kept("remember that the spare key is in the blue tin"),
        )
        assertEquals(listOf("My wife's birthday is May 3"), kept("Remember my wife's birthday is May 3."))
        assertEquals(listOf("I take my coffee black"), kept("Alfred, remember that I take my coffee black"))
        assertEquals(listOf("The gate code changed"), kept("Hey, can you remember that the gate code changed"))
        assertEquals(listOf("The meeting moved to 3"), kept("Please remember, the meeting moved to 3"))
        assertEquals(listOf("I'm vegetarian"), kept("Keep in mind that I'm vegetarian, thanks"))
        assertEquals(
            listOf("The wifi password is on the fridge"),
            kept("remember this: the wifi password is on the fridge"),
        )
        assertEquals(listOf("The dentist is on Tuesday"), kept("don't forget that the dentist is on Tuesday"))
    }

    @Test
    fun `an ask at the end keeps the fact before it`() {
        val fact = listOf("My locker code is on the blue card")
        assertEquals(fact, kept("My locker code is on the blue card, remember that."))
        assertEquals(fact, kept("My locker code is on the blue card. Remember that."))
    }

    @Test
    fun `an ask beside a question keeps only the ask`() {
        assertEquals(
            listOf("The plumber comes Tuesday"),
            kept("What's the weather? Also remember that the plumber comes Tuesday."),
        )
    }

    @Test
    fun `nothing he did not ask for is kept`() {
        for (words in listOf(
            "I love hiking",
            "the spare key lives in the blue tin, anyway what's due today",
            "I'll try to remember that.",
            "Okay I'll remember that.",
            "note that the wifi password changed",
            "Hey, remember that.",
            "remember it",
            "remember me",
        )) {
            assertEquals(words, emptyList<String>(), kept(words))
        }
    }

    @Test
    fun `a question or a reminder is never a fact to keep`() {
        for (words in listOf(
            "do you remember where I parked",
            "Can you remember what I said?",
            "Do you remember that?",
            "remember when we went to Tahoe",
            "remember that time we went to Tahoe",
            "remember to buy milk",
            "Don't forget to call mom",
            "read my newest email and remember what it says",
        )) {
            assertEquals(words, emptyList<String>(), kept(words))
        }
    }

    @Test
    fun `a fact longer than a sentence is not kept`() {
        assertEquals(emptyList<String>(), kept("remember that " + "word ".repeat(RememberAsk.MAX_CHARS)))
    }
}
