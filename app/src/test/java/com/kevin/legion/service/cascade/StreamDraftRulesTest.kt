package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drafting on the streaming transcriber's running guess (Kevin 2026-12-07, "start thinking early"):
 * when it may run, how the guess is put together, and the word match that decides whether a draft
 * is kept. Invented words only.
 */
class StreamDraftRulesTest {

    @Test
    fun `stream drafts run only for a streamed utterance, with the same setting the cloud drafts use`() {
        for (speculate in listOf(true, false)) {
            for (cloud in listOf(true, false)) {
                for (engine in listOf(true, false)) {
                    assertFalse(SpeculationRules.streamDrafts(speculate, cloud, engine, streamed = false))
                    assertEquals(
                        speculate && cloud && !engine,
                        SpeculationRules.streamDrafts(speculate, cloud, engine, streamed = true),
                    )
                    // Never both on one utterance.
                    assertFalse(
                        SpeculationRules.streamDrafts(speculate, cloud, engine, streamed = true) &&
                            CascadeRules.cloudDrafts(speculate, cloud, engine, streamed = true),
                    )
                }
            }
        }
    }

    @Test
    fun `words drop case, punctuation and spacing and keep the words and digits`() {
        assertEquals("remind me to call mom at 5", SpeculationRules.words("  Remind me, to call Mom at 5! "))
        assertEquals("what's on today", SpeculationRules.words("What’s on today?"))
        assertEquals("", SpeculationRules.words(" ... "))
    }

    @Test
    fun `a re-punctuated final is the same turn, a changed word is not`() {
        assertTrue(SpeculationRules.sameWords("remind me to call mom", "Remind me to call Mom."))
        assertFalse(SpeculationRules.sameWords("remind me to call mom", "Remind me to call Tom."))
        assertFalse(SpeculationRules.sameWords("remind me to call", "Remind me to call Mom."))
    }

    @Test
    fun `a word prefix is whole words only`() {
        assertTrue(SpeculationRules.sameWordsPrefix("Remind me", "remind me to call"))
        assertTrue(SpeculationRules.sameWordsPrefix("Remind me.", "remind me"))
        assertFalse(SpeculationRules.sameWordsPrefix("Remind m", "remind me to call"))
        assertFalse(SpeculationRules.sameWordsPrefix("", "remind me"))
    }

    @Test
    fun `the guess is the finals then the interim, never a word twice`() {
        assertEquals("Remind me", StreamGuess.of(emptyList(), " Remind me "))
        assertEquals("Remind me to call", StreamGuess.of(listOf("Remind me"), " to call"))
        assertEquals("Remind me to call", StreamGuess.of(listOf("Remind", " me"), " to call"))
        // An interim that already repeats the finals stands alone.
        assertEquals("Remind me to call", StreamGuess.of(listOf("Remind me"), "Remind me to call"))
        assertEquals("Remind me.", StreamGuess.of(listOf("Remind me."), ""))
        assertEquals("", StreamGuess.of(emptyList(), "  "))
    }
}
