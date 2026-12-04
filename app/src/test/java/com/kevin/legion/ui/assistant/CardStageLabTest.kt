package com.kevin.legion.ui.assistant

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kevin.legion.assistant.cards.CardDestination
import com.kevin.legion.assistant.cards.ConversationCard
import com.kevin.legion.assistant.cards.ServerCards
import com.kevin.legion.board.LabFixture
import com.kevin.legion.ui.theme.soft.SoftTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The Lab card on the card stage (LAB-517 T2), drawn from `shared/cards/lab.json`: per project its
 * name, counts and the questions under it, where work runs with what waits on him under each
 * machine (an approval on no machine of his included), GitHub's lines, and GitHub not set up said
 * in the engine's words, and its link, "Open Lab". A board never sent is said in the note and never
 * as "nothing open", and a project whose cards all wait on him is never "Nothing open" either.
 * Made-up data only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardStageLabTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun show(card: JSONObject) {
        val lab = ServerCards.parse(card) as ConversationCard.Lab
        rule.setContent { SoftTheme { CardStage(listOf(lab), onClose = {}, onOpen = {}) } }
    }

    @Test
    fun `projects, their counts and questions, the machines and GitHub are on the card`() {
        show(LabFixture.card)
        rule.onNodeWithText("Lab").assertExists()
        rule.onNodeWithText("The laptop's board, sent 3 minutes ago.").assertExists()
        rule.onNodeWithText("LEGION phone").assertExists()
        rule.onNodeWithText("2 working, 1 testing or shipping, 1 waiting on you, 3 done today").assertExists()
        rule.onNodeWithText("Pick a teapot colour").assertExists()
        rule.onNodeWithText("Question, waiting 1 h").assertExists()
        rule.onNodeWithText("Jeep").assertExists()
        // Its cards all wait on him: counted, never "Nothing open" above its own questions.
        rule.onNodeWithText("3 waiting on you, 1 answer not picked up yet").assertExists()
        rule.onNodeWithText("Nothing open").assertDoesNotExist()
        rule.onNodeWithText("And 2 more.").assertExists()
        rule.onNodeWithText("WHERE WORK RUNS").assertExists()
        rule.onNodeWithText("Workshop PC").assertExists()
        rule.onNodeWithText("On, busy. 2 sessions, 1 task running.").assertExists()
        rule.onNodeWithText("garden planner").assertExists()
        rule.onNodeWithText("Waiting on you, 12 min").assertExists()
        rule.onNodeWithText("Claude task 41").assertExists()
        rule.onNodeWithText("Waits for your yes, 30 min").assertExists()
        // An approval on no machine of his is drawn under "No machine", never a blank row.
        rule.onNodeWithText("No machine").assertExists()
        rule.onNodeWithText("Claude task 7").assertExists()
        rule.onNodeWithText("Waits for your yes, 3 h").assertExists()
        // A task waiting for him to pick a machine waits there too, in words (LAB-517 T2 review 2).
        rule.onNodeWithText("Claude task 9").assertExists()
        rule.onNodeWithText("Waits for you to pick a machine, 45 min").assertExists()
        rule.onNodeWithText("GITHUB").assertExists()
        rule.onNodeWithText("The latest builds passed. 2 open pull requests, 1 open issue.").assertExists()
        rule.onNodeWithText(LabFixture.words.getJSONArray("repos").getString(2)).assertExists()
        rule.onNodeWithText("Nothing is open on the board.").assertDoesNotExist()
    }

    @Test
    fun `the link reads Open Lab and opens the Lab`() {
        val lab = ServerCards.parse(LabFixture.card) as ConversationCard.Lab
        var opened: CardDestination? = null
        rule.setContent { SoftTheme { CardStage(listOf(lab), onClose = {}, onOpen = { opened = it }) } }
        // The words are "Open Lab"; the stage draws every card's link in caps.
        assertEquals("Open Lab", CardDestination.LAB.words)
        rule.onNodeWithText("OPEN LAB").performClick()
        assertEquals(CardDestination.LAB, opened)
        assertEquals(com.kevin.legion.ui.LegionRoute.LAB, cardRoute(CardDestination.LAB))
    }

    @Test
    fun `GitHub not set up is the engine's sentence, never an empty list`() {
        val notSet = LabFixture.words.getString("github_not_set")
        val github = JSONObject().put("state", "not_configured").put("note", notSet)
        show(LabFixture.card.put("github", github.put("repos", JSONArray()).put("more", 0)))
        rule.onNodeWithText(notSet).assertExists()
        rule.onNodeWithText("sample").assertDoesNotExist()
    }

    @Test
    fun `a board never sent says so in the note, and nothing open is said only for a board sent`() {
        val never = "The laptop has never sent its board to the engine, so I don't know what's in flight."
        show(LabFixture.card.put("board", "never_sent").put("note", never).put("projects", JSONArray()))
        rule.onNodeWithText(never).assertExists()
        rule.onNodeWithText("Nothing is open on the board.").assertDoesNotExist()
        rule.onNodeWithText("LEGION phone").assertDoesNotExist()
    }

    @Test
    fun `a board sent with no project says nothing is open`() {
        show(LabFixture.card.put("projects", JSONArray()))
        rule.onNodeWithText("Nothing is open on the board.").assertExists()
    }
}
