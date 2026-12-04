package com.kevin.legion.board

import org.json.JSONArray
import org.json.JSONObject

/**
 * The lab (LAB-517 T2) as the phone reads it: the engine's Lab card (`server/board/lab.py`,
 * `GET /api/lab` and `lab_status`), and the words its card and the Lab screen draw ([LabWords]).
 * The engine builds every part; nothing here works a figure out. `shared/cards/lab.json` is the
 * made-up example the engine's and the phone's tests both read.
 *
 * [at]: when the engine built it, `yyyy-MM-ddTHH:mm` on the household's clock, null when absent.
 * [freshness]: the card's `note`, the board's freshness line or the engine's "never sent" sentence.
 * [boardSent] false: the laptop has never sent its board, so [projects] is empty and unknown.
 */
data class LabView(
    val at: String?, val freshness: String, val boardSent: Boolean,
    val projects: List<LabProject>, val places: List<LabPlace>, val github: LabGitHub,
)

/**
 * One board project (the card's `project`), the board's own column counts, and [more] needs not shown.
 * [waiting]: every question waiting on him ([needs] shows the first few); [answered]: answers he gave
 * that the card's owner has not picked up. Both are open, so neither project reads "Nothing open".
 */
data class LabProject(
    val id: String, val name: String, val working: Int, val testing: Int, val queued: Int, val done: Int,
    val waiting: Int, val answered: Int, val needs: List<LabNeed>, val more: Int,
)

/**
 * [kind] is [LabWords.QUESTION], [LabWords.SESSION], [LabWords.APPROVAL] or [LabWords.PICK_MACHINE].
 */
data class LabNeed(val kind: String, val title: String, val ageMin: Long)

/**
 * One of his Claude machines, or "No machine" for approvals and pick-machine tasks with none of
 * his. [state] is `idle`, `busy`, `offline` or `unknown`; "No machine" is `none`.
 */
data class LabPlace(
    val name: String, val state: String, val sessions: Int, val tasks: Int, val needs: List<LabNeed>, val more: Int,
)

/** [configured] false: GitHub is not set up on the engine, and [note] says so in words. */
data class LabGitHub(val configured: Boolean, val note: String?, val repos: List<LabRepo>, val more: Int)

/**
 * One repo's counts. Not [read]: [note] says why nothing was read, and nothing else is known.
 * [issues] is null when [capped] (100 or more pull requests: issues were not counted).
 */
data class LabRepo(
    val repo: String, val read: Boolean, val builds: String? = null, val pullRequests: Int = 0,
    val issues: Int? = null, val capped: Boolean = false, val readAt: String? = null, val note: String? = null,
)

/** The engine's snake_case wire shape, both ways (as [com.kevin.legion.assistant.cards.ServerCards]). */
object LabJson {

    fun parse(o: JSONObject): LabView {
        val github = o.optJSONObject("github") ?: JSONObject()
        return LabView(
            at = o.str("at"),
            freshness = o.optString("note"),
            boardSent = o.optString("board") == BOARD_SENT,
            projects = o.objects("projects").map { p ->
                LabProject(
                    p.getString("id"), p.getString("name"), p.optInt("working"), p.optInt("testing"),
                    p.optInt("queued"), p.optInt("done"), p.optInt("waiting"), p.optInt("answered"), needs(p),
                    p.optInt("more"),
                )
            },
            places = o.objects("places").map { p ->
                LabPlace(p.getString("name"), p.optString("state"), p.optInt("sessions"), p.optInt("tasks"), needs(p),
                    p.optInt("more"))
            },
            github = LabGitHub(
                configured = github.optString("state") == GITHUB_OK,
                note = github.str("note"),
                repos = github.objects("repos").map { r ->
                    // isNull is also true for a key that is absent: a not-read repo carries no issues.
                    val issues = if (r.isNull("issues")) null else r.optInt("issues")
                    LabRepo(r.getString("repo"), r.optBoolean("read"), r.str("builds"), r.optInt("pull_requests"),
                        issues, r.optBoolean("capped"), r.str("read_at"), r.str("note"))
                },
                more = github.optInt("more"),
            ),
        )
    }

    fun write(out: JSONObject, v: LabView): JSONObject {
        v.at?.let { out.put("at", it) }
        return out.put("note", v.freshness)
            .put("board", if (v.boardSent) BOARD_SENT else "never_sent")
            .put("projects", JSONArray(v.projects.map { p ->
                JSONObject().put("id", p.id).put("name", p.name).put("working", p.working).put("testing", p.testing)
                    .put("queued", p.queued).put("done", p.done).put("waiting", p.waiting).put("answered", p.answered)
                    .put("needs", needs(p.needs)).put("more", p.more)
            }))
            .put("places", JSONArray(v.places.map { p ->
                JSONObject().put("name", p.name).put("state", p.state).put("sessions", p.sessions).put("tasks", p.tasks)
                    .put("needs", needs(p.needs)).put("more", p.more)
            }))
            .put("github", JSONObject()
                .put("state", if (v.github.configured) GITHUB_OK else "not_configured")
                .apply { v.github.note?.let { put("note", it) } }
                .put("repos", JSONArray(v.github.repos.map(::repo)))
                .put("more", v.github.more))
    }

    private fun repo(r: LabRepo): JSONObject {
        val out = JSONObject().put("repo", r.repo).put("read", r.read)
        if (!r.read) return out.put("note", r.note ?: "")
        return out.put("builds", r.builds ?: "unknown").put("pull_requests", r.pullRequests)
            .put("issues", r.issues ?: JSONObject.NULL).put("capped", r.capped)
            .put("read_at", r.readAt ?: JSONObject.NULL)
    }

    private fun needs(o: JSONObject): List<LabNeed> =
        o.objects("needs").map { LabNeed(it.optString("kind"), it.optString("title"), it.optLong("age_min")) }

    private fun needs(list: List<LabNeed>) =
        JSONArray(list.map { JSONObject().put("kind", it.kind).put("title", it.title).put("age_min", it.ageMin) })

    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }

    private fun JSONObject.objects(key: String): List<JSONObject> =
        (optJSONArray(key) ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }

    private const val BOARD_SENT = "ok"
    private const val GITHUB_OK = "ok"
}

/** The words the Lab card and the Lab screen both draw, so the two never say a thing differently. */
object LabWords {
    const val QUESTION = "question"
    const val SESSION = "session"
    const val APPROVAL = "approval"

    /** A Claude task that waits for him to pick a machine: nothing runs until he does (T2 review 2). */
    const val PICK_MACHINE = "pick_machine"

    /** The engine's state for the "No machine" place (`board.lab.NO_MACHINE_STATE`). */
    const val NO_MACHINE_STATE = "none"

    /** A board the laptop sent with nothing on it; never said for a board it did not send. */
    const val NOTHING_OPEN = "Nothing is open on the board."
    const val NO_MACHINE = "No laptop has connected to Claude yet."

    /**
     * "2 working, 1 testing or shipping, 1 waiting on you, 3 done today", or "Nothing open". What
     * waits on him is counted too (LAB-517 T2 review): before, a project whose cards all waited on
     * him read "Nothing open" above its own questions.
     */
    fun counts(p: LabProject): String = listOf(
        p.working to "working",
        p.testing to "testing or shipping",
        p.waiting to "waiting on you",
        p.answered to if (p.answered == 1) "answer not picked up yet" else "answers not picked up yet",
        p.queued to "queued",
        p.done to "done today",
    ).filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" }.ifBlank { "Nothing open" }

    fun need(n: LabNeed): String = need(n.kind, n.ageMin)

    /** [ageMin] null: when the wait began is not known, so no age is said (never "just now"). */
    fun need(kind: String, ageMin: Long?): String {
        val age = ageMin?.let(::age)
        return when (kind) {
            SESSION -> "Waiting on you" + (age?.let { ", $it" } ?: "")
            APPROVAL -> "Waits for your yes" + (age?.let { ", $it" } ?: "")
            PICK_MACHINE -> "Waits for you to pick a machine" + (age?.let { ", $it" } ?: "")
            else -> "Question, waiting" + (age?.let { " $it" } ?: "")
        }
    }

    /** "just now", "12 min", "3 h". */
    fun age(minutes: Long): String = when {
        minutes < JUST_NOW -> "just now"
        minutes < MINUTES_PER_HOUR -> "$minutes min"
        else -> "${minutes / MINUTES_PER_HOUR} h"
    }

    fun place(p: LabPlace): String = place(p.state, p.sessions, p.tasks)

    /** "On, busy. 2 sessions, 1 task running." */
    fun place(state: String, sessions: Int, tasks: Int): String {
        // "No machine" is no machine, so it has no on/off and no session count to say (LAB-517 T2 review 3).
        if (state == NO_MACHINE_STATE) return "Not on a machine yet."
        val on = when (state) {
            "idle" -> "On, idle"
            "busy" -> "On, busy"
            "offline" -> "Off or offline"
            else -> "Unknown"
        }
        val running = if (tasks > 0) ", $tasks ${if (tasks == 1) "task" else "tasks"} running" else ""
        return "$on. $sessions ${if (sessions == 1) "session" else "sessions"}$running."
    }

    /** "The latest builds passed. 2 open pull requests, 1 open issue.", or why it was not read. */
    fun repo(r: LabRepo): String {
        if (!r.read) return r.note.orEmpty()
        val builds = when (r.builds) {
            "passing" -> "The latest builds passed"
            "failing" -> "A build is failing"
            "running" -> "A build is running"
            "none" -> "No builds yet"
            else -> "The builds are in an unclear state"
        }
        val issues = r.issues
        val counts = if (r.capped || issues == null) {
            "100 or more open pull requests, issues not counted"
        } else {
            "${open(r.pullRequests, "pull request")}, ${open(issues, "issue")}"
        }
        return "$builds. $counts."
    }

    private fun open(n: Int, what: String) = "$n open $what${if (n == 1) "" else "s"}"

    private const val JUST_NOW = 2L
    private const val MINUTES_PER_HOUR = 60L
}
