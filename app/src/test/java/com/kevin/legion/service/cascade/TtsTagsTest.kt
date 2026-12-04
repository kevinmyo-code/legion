@file:Suppress("MaxLineLength") // test fixtures and assertions read best on one line

package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [TtsTags]: tags only where they fit, only on the voice's text. Invented lines. */
class TtsTagsTest {
    private fun speech(s: String, budget: TtsTags.Budget = TtsTags.Budget(), plain: Boolean = false) =
        TtsTags.forSpeech(s, budget, plain)

    @Test
    fun `strip removes every tag and tidies the spaces`() {
        assertEquals("That went well. Enjoy the evening.", TtsTags.strip("That went well. <chuckle> Enjoy the evening."))
        assertEquals("Fine.", TtsTags.strip("Fine <long pause>."))
        assertEquals("No tags here.", TtsTags.strip("No tags here."))
        assertFalse(TtsTags.hasTag(TtsTags.strip("<laugh> <sigh> a <short pause> b")))
    }

    @Test
    fun `only the allowlist reaches the voice, one per sentence`() {
        assertEquals("Well, that happened. <chuckle>", speech("Well, that happened. <chuckle>"))
        assertEquals("Long day <sigh> but done with it.", speech("Long day <sigh> but done with it."))
        assertEquals("Take it easy.", speech("Take it easy. <long pause>"))
        assertEquals("Take it easy.", speech("<breath> Take it easy."))
        assertEquals("Ha <laugh> good one.", speech("Ha <laugh> good one <chuckle>."))
    }

    @Test
    fun `figures, codes, money and bad news never carry a tag`() {
        for (s in listOf(
            "You have 45 dollars left. <chuckle>",
            "The code is P0420 <sigh>.",
            "It's due on the 18th <short pause>.",
            "Sorry, that did not work. <sigh>",
            "Nothing was cleared <chuckle>.",
            "Your quiz is overdue. <laugh>",
        )) {
            assertFalse(s, TtsTags.hasTag(speech(s)))
        }
        assertFalse(TtsTags.hasTag(speech("A fine evening. <chuckle>", plain = true)))
    }

    @Test
    fun `bad news with a figure and no old marker word is bad news, and good news with a figure is not`() {
        for (s in BAD_WITH_FIGURES) assertTrue(s, TtsTags.badNews(s))
        for (s in GOOD_WITH_FIGURES) assertFalse(s, TtsTags.badNews(s))
    }

    @Test
    fun `at most two per reply`() {
        val b = TtsTags.Budget()
        assertTrue(TtsTags.hasTag(speech("One. <chuckle>", b)))
        assertTrue(TtsTags.hasTag(speech("Two. <laugh>", b)))
        assertFalse(TtsTags.hasTag(speech("Three. <sigh>", b)))
        assertEquals(0, b.left)
    }

    companion object {
        /** Review 12-04 r1 F1: each went upbeat once the figure rule no longer guarded it. Invented lines. */
        val BAD_WITH_FIGURES = listOf(
            "You're \$200 over budget.",
            "You are 40 dollars over the limit.",
            "That puts you 3 percent over your limit.",
            "You owe \$40.",
            "Your account owes \$40.",
            "You owed \$12 on the 3rd.",
            "You're still owing 2 payments.",
            "Checking is overdrawn by \$15.",
            "That was a \$35 overdraft fee.",
            "You overspent by \$60 this week.",
            "3 assignments are past due.",
            "You're 2 workouts behind.",
            "Record 42 wasn't saved.",
            "The 2 events weren't added.",
            "Your 3 receipts aren't in yet.",
            "The \$40 transfer hasn't cleared.",
            "Your 2 refunds haven't arrived.",
            "It hadn't synced by 9.",
            "You shouldn't spend the \$90.",
            "It wouldn't take the \$12.",
            "The payment of \$40 isn't through yet.",
            "Your card ending 4421 was declined.",
            "The \$500 claim was denied.",
            "2 uploads were rejected.",
            "The \$30 check bounced.",
            "Insufficient funds for the \$80 bill.",
            "You have 2 unpaid bills.",
            "Please call or text 988.",
            "If you are in danger, call 911.",
            "The crisis line is open 24 hours.",
            "The Lifeline is free, 24 hours a day.",
            "The hotline is open 24 hours, 7 days.",
            "I can’t move the \$40.",
            "I couldn’t add the 3 items.",
            "It won’t take the \$12.",
            "It didn’t save the 2 notes.",
            "Record 42 isn’t saved.",
            "You lost \$40 on that trade.",
            "You lost 40 dollars on that trade.",
            "You lost your keys at 3.",
            "We lost the connection at 9 15.",
        )

        /** Good news with a figure, the review's left-out words included: never bad news. Invented lines. */
        val GOOD_WITH_FIGURES = listOf(
            "You've lost 3 pounds, well done!",
            "You lost another 2.5 kg this month.",
            "You've lost 2 inches off your waist.",
            "You lost 4 more pounds!",
            "No problem! Your timer is set for 5 minutes.",
            "No problems on the car, all 4 tyres are fine.",
            "Not bad, 10,000 steps today.",
            "Not too bad, 7 hours of sleep.",
            "You saved \$40 over the weekend.",
            "Your \$40 refund is due Friday.",
            "Your weight is down 3 pounds.",
            "A short walk, 2 miles.",
            "Don't forget, you saved \$20.",
            "It doesn't get better than 3 wins.",
            "You're \$50 under budget.",
            "Your balance is \$988.",
            "You spent \$1,988 less this year.",
            "Good morning! You have 3 events today.",
        )
    }
}
