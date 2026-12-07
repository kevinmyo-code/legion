package com.kevin.legion.service.turn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether his words so far read as finished (Kevin 2026-12-07): the second signal behind the lower
 * early bar. One-sided by design: a wrong "no" only keeps the old bar. Invented words only.
 */
class TurnWordsTest {

    @Test
    fun `the last word is found through punctuation and case`() {
        assertEquals("mom", TurnWords.lastWord("Remind me to call Mom."))
        assertEquals("what's", TurnWords.lastWord("so, what's"))
        assertEquals("what's", TurnWords.lastWord("so, What\u2019s"))
        assertNull(TurnWords.lastWord(" ... "))
    }

    @Test
    fun `a sentence ending on a word that leaves it open does not read finished`() {
        val open = listOf("add milk and", "remind me to", "what's the", "call my", "it was", "so um", "Book it for")
        for (text in open) {
            assertFalse(text, TurnWords.endsClosed(text))
        }
    }

    @Test
    fun `commands and questions that end on short words read finished`() {
        for (text in listOf("turn it on", "what's that", "add milk", "remind me to call mom", "stop", "what's up")) {
            assertTrue(text, TurnWords.endsClosed(text))
        }
        assertFalse(TurnWords.endsClosed(""))
    }

    @Test
    fun `a guess that has not caught up with his last speech never reads finished`() {
        assertTrue(TurnWords.lookFinished("add milk", guessAtMs = 1_000, lastSpeechAtMs = 1_000))
        assertTrue(TurnWords.lookFinished("add milk", guessAtMs = 1_200, lastSpeechAtMs = 1_000))
        assertFalse(TurnWords.lookFinished("add milk", guessAtMs = 900, lastSpeechAtMs = 1_000))
        assertFalse(TurnWords.lookFinished("add milk and", guessAtMs = 1_200, lastSpeechAtMs = 1_000))
        assertFalse(TurnWords.lookFinished("add milk", guessAtMs = 1_200, lastSpeechAtMs = 0))
    }
}
