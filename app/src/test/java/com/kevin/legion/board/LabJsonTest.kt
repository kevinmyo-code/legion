package com.kevin.legion.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Lab card's wire shape (LAB-517 T2) against `shared/cards/lab.json`, the example the engine's
 * tests read too: it parses, [LabWords] say the fixture's words, and a write reads back the same.
 * Made-up data only.
 */
@RunWith(RobolectricTestRunner::class)
class LabJsonTest {

    private val view = LabJson.parse(LabFixture.card)
    private val words = LabFixture.words

    @Test
    fun `the shared card parses, a not-read repo keeps only its note`() {
        assertEquals("2031-04-02T10:00", view.at)
        assertEquals("The laptop's board, sent 3 minutes ago.", view.freshness)
        assertTrue(view.boardSent)
        assertEquals(listOf("phone", "jeep"), view.projects.map { it.id })
        assertEquals(LabNeed(LabWords.QUESTION, "Pick a teapot colour", 95), view.projects[0].needs.single())
        assertEquals(2, view.projects[1].more)
        assertEquals(listOf("Workshop PC", "No machine"), view.places.map { it.name })
        assertTrue(view.github.configured)
        val (sample, busy, gone) = view.github.repos
        assertEquals(LabRepo("example-user/sample", true, "passing", 2, 1, false, "2031-04-02T09:59"), sample)
        assertNull(busy.issues)
        assertTrue(busy.capped)
        assertFalse(gone.read)
        assertNull(gone.builds)
        assertTrue(gone.note!!.startsWith("Nothing was read from GitHub for example-user/gone."))
    }

    @Test
    fun `the words are the fixture's words`() {
        val projects = words.getJSONArray("projects")
        view.projects.forEachIndexed { i, p ->
            val said = projects.getJSONObject(i)
            assertEquals(said.getString("counts"), LabWords.counts(p))
            assertEquals(strings(said, "needs"), p.needs.map(LabWords::need))
        }
        val places = words.getJSONArray("places")
        view.places.forEachIndexed { i, p ->
            val said = places.getJSONObject(i)
            assertEquals(said.getString("line"), LabWords.place(p))
            assertEquals(strings(said, "needs"), p.needs.map(LabWords::need))
        }
        val repos = words.getJSONArray("repos")
        assertEquals((0 until repos.length()).map { repos.getString(it) }, view.github.repos.map(LabWords::repo))
    }

    @Test
    fun `ages and machine states in words`() {
        assertEquals("just now", LabWords.age(1))
        assertEquals("59 min", LabWords.age(59))
        assertEquals("2 h", LabWords.age(150))
        assertEquals("Waits for your yes", LabWords.need(LabWords.APPROVAL, null))
        assertEquals("Question, waiting", LabWords.need(LabWords.QUESTION, null))
        assertEquals("On, idle. 1 session.", LabWords.place("idle", 1, 0))
        assertEquals("Off or offline. 0 sessions, 2 tasks running.", LabWords.place("offline", 0, 2))
        assertEquals("Nothing open", LabWords.counts(LabProject("home", "Home", 0, 0, 0, 0, 0, 0, emptyList(), 0)))
        val answered = LabProject("home", "Home", 0, 0, 0, 0, 0, 2, emptyList(), 0)
        assertEquals("2 answers not picked up yet", LabWords.counts(answered))
    }

    @Test
    fun `write then parse gives the same view`() {
        assertEquals(view, LabJson.parse(LabJson.write(JSONObject(), view)))
        val unset = view.copy(
            boardSent = false,
            projects = emptyList(),
            github = LabGitHub(false, words.getString("github_not_set"), emptyList(), 0),
        )
        assertEquals(unset, LabJson.parse(LabJson.write(JSONObject(), unset)))
    }

    private fun strings(o: JSONObject, key: String): List<String> =
        o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }
}
