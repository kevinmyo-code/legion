package com.kevin.legion.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-04 phone run: "how's it going, tell me something interesting about octopuses" ran Google Search
 * on 3 of 3 runs. Search rides every voice request and the model picks it; the instruction told it to
 * search "anything current or specific", and an octopus fact is specific. Presence only, like
 * [AriaBrainHonestyClauseTest]: whether the model obeys is the voice eval's to show.
 */
class SearchRuleTest {
    @Test
    fun `search is for what changes or what he asks to look up, never for general knowledge`() {
        assertFalse(SHARED_INSTRUCTIONS.contains("current or specific"))
        assertTrue(SHARED_INSTRUCTIONS.contains("Use your search tool only for what changes"))
        assertTrue(SHARED_INSTRUCTIONS.contains("General knowledge needs no search."))
        // The asked-for look-up and the changing facts keep their search.
        assertTrue(SHARED_INSTRUCTIONS.contains("news, scores, prices, weather and forecasts"))
        assertTrue(SHARED_INSTRUCTIONS.contains("whenever the user asks you to look something up"))
    }

    /**
     * 12-07 phone run: "when is my programming class" ran Google Search four times in round 1
     * (`llm_round parts=toolCall,toolResponse x4,call`, first part at 4209 ms against about 0.9 s for
     * a round with no search) before it called `day`. Presence only, as above.
     */
    @Test
    fun `his own life is read from his tools, never searched on the web`() {
        assertTrue(
            SHARED_INSTRUCTIONS.contains("Nor does his own life: his classes, plans and people are in his tools"),
        )
    }
}
