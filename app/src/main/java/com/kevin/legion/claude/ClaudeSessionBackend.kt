package com.kevin.legion.claude

import java.time.Instant

/** A machine's spoken name and what the engine says about it (`GET status/`, ADR 0067). */
data class ClaudeMachine(
    val name: String,
    /** `full` (the Alienware) or `listed` (the work laptop: summaries only, never files). */
    val scope: String,
    /** `idle`, `busy` or `offline` (no heartbeat for 180 s), computed by the engine at read time. */
    val state: String,
    val lastSeenAt: Instant?,
    val running: List<Int>,
    /** The helper's live step for each running task, keyed by task id (status extras). */
    val progress: Map<Int, String>,
    /** The workflows this machine published (worker-workflows ticket 03), names and one-liners. */
    val workflows: List<ClaudeWorkflowName> = emptyList(),
    /** Latest health snapshot (laptop-health 2026-11-10); null for a machine that sends none. */
    val health: LaptopHealth? = null,
) {
    val isOnline: Boolean get() = state != STATE_OFFLINE
    val summariesOnly: Boolean get() = scope == SCOPE_LISTED

    companion object {
        const val STATE_OFFLINE = "offline"
        const val STATE_BUSY = "busy"
        const val SCOPE_LISTED = "listed"
    }
}

/** One interactive Claude Code session a machine reported (ruling 11). */
data class ClaudeCodeSession(
    val machine: String,
    val project: String,
    /** `waiting` means it is waiting on Kevin; the engine sorts those first. */
    val state: String,
    /** Null on the work laptop: its prompts never reach the engine (ruling 5). */
    val lastPromptSummary: String?,
    val lastSeenAt: Instant?,
    /** Claude Code's own id for the session; blank from an engine before alfred-sessions. */
    val sessionId: String = "",
    /** The session's own name (`/rename`); blank when unknown or from the work laptop. */
    val name: String = "",
    /** When its current wait on Kevin began; null unless waiting. One alert per wait keys on it. */
    val waitingSince: Instant? = null,
) {
    val waitingOnYou: Boolean get() = state == STATE_WAITING

    /** What Alfred calls it: its name, else its project folder. */
    val spokenName: String get() = name.ifBlank { project.ifBlank { "unnamed" } }

    /** `check`'s line for it, by its own name when it has one (alfred-sessions 2026-11-22). */
    val spokenLine: String get() {
        val doing = lastPromptSummary?.let { ": $it" } ?: ""
        val folder = if (name.isNotBlank() && project.isNotBlank()) " ($project)" else ""
        return "Session $spokenName$folder on the $machine, " + (if (waitingOnYou) "waiting on you" else state) + doing
    }

    companion object {
        const val STATE_WAITING = "waiting"
    }
}

data class ClaudeStatus(
    val machines: List<ClaudeMachine>,
    val sessions: List<ClaudeCodeSession>,
    /**
     * False when the engine's `status/` names no workflows field at all: an engine from before
     * workflows (claude_session 0007), which would take a workflow request as an ordinary task.
     */
    val workflowsKnown: Boolean = true,
)

/**
 * A file a task found on the laptop. Listed, not uploaded, until Kevin says yes (ruling 8), or
 * requested at once on a `deliver: files` task (ADR 0080: naming the files was the yes).
 */
data class ClaudeTaskFile(
    val id: Int,
    val name: String,
    val size: Long?,
    val uploaded: Boolean,
    val requested: Boolean,
    /** The type it was uploaded as; blank until it is uploaded. */
    val contentType: String = "",
    /** The asking member's phone said it has it (ADR 0080). */
    val received: Boolean = false,
    /** Its bytes are deleted from the engine: received, or 24 h after upload (ADR 0080). */
    val gone: Boolean = false,
) {
    /** An HTML file: on a `deliver: phone` task, the page itself (claude-session ticket 09). */
    val isPage: Boolean get() = name.lowercase().let { it.endsWith(".html") || it.endsWith(".htm") }
}

/**
 * A delivered page that has reached the engine (ticket 09). [url] is a signed link that opens
 * without a token for about ten minutes, so it is read fresh from the task every time it is
 * opened and never stored.
 */
data class ClaudePage(val id: Int, val filename: String, val title: String, val size: Long?, val url: String)

/**
 * One step a task's helper reported while it ran ("reading Downloads"), with when the engine
 * first heard it. The engine keeps the last 20 per task and none for a summaries-only machine.
 */
data class ClaudeStep(val at: Instant?, val text: String)

/** One task as `GET tasks/` and `GET tasks/{id}/` serve it. [machine] is the machine's name. */
data class ClaudeTask(
    val id: Int,
    val request: String,
    val machine: String?,
    val status: String,
    val summary: String?,
    val question: String?,
    val createdAt: Instant?,
    val finishedAt: Instant?,
    val files: List<ClaudeTaskFile>,
    val parent: Int?,
    val origin: String,
    val deliver: String?,
    val confirms: Boolean,
    val progress: String?,
    val progressAt: Instant?,
    /** Delivered pages already on the engine (ticket 09), each with a fresh signed link. */
    val pages: List<ClaudePage> = emptyList(),
    /** The last steps, kept after the task finishes (the engine serves them newest first). */
    val steps: List<ClaudeStep> = emptyList(),
    /** `ask`, `memory_review` or `workflow` (worker-workflows ticket 03). */
    val kind: String = KIND_ASK,
    /** The workflow's name (`log-audit`) on a workflow task, else null. */
    val workflow: String? = null,
    /** The words Kevin said after the workflow's name, or null. */
    val params: String? = null,
) {
    /** The engine started it on a workflow's schedule (catch-up, ticket 04), not Kevin. */
    val isScheduled: Boolean get() = origin == ClaudeTaskDraft.ORIGIN_SCHEDULE

    val isFinished: Boolean get() = status in FINISHED

    /** The newest step the history holds, or null. Never the whole list: that is the screen's. */
    val latestStep: String? get() = ClaudeSteps.newestFirst(steps).firstOrNull()?.text
    val needsConfirmation: Boolean get() = status == NEEDS_CONFIRMATION

    /**
     * A card asking to send a message to one of Kevin's Claude sessions (alfred-sessions, Kevin's
     * ruling 2026-11-22: he reads the exact text on the card and approves it there). The worker
     * writes this question from its stored plan (`tools/claude_session/sessions.py` `question`),
     * so the prefix is the worker's own words, never the model's.
     */
    val isSessionSendCard: Boolean
        get() = needsConfirmation && question?.startsWith(SESSION_SEND_PREFIX) == true

    /** Kevin asked for the result as a page on his phone. */
    val wantsPage: Boolean get() = deliver == ClaudeTaskDraft.DELIVER_PHONE

    /** The page was made and asked for, and has not reached the engine yet. */
    val pagePending: Boolean get() = wantsPage && pages.isEmpty() && files.any { it.isPage && !it.uploaded }

    /** Kevin asked for files on his phone (ADR 0080): they come and open without another yes. */
    val wantsFiles: Boolean get() = deliver == ClaudeTaskDraft.DELIVER_FILES

    /** The files coming to the phone: requested at the finish, because naming them was the yes. */
    val deliveredFiles: List<ClaudeTaskFile> get() = if (wantsFiles) files.filter { it.requested } else emptyList()

    /** Files a result may offer for `send_file`: not a delivered page, not files already sent. */
    val offeredFiles: List<ClaudeTaskFile> get() =
        files.filterNot { (wantsPage && it.isPage) || (wantsFiles && it.requested) }

    /**
     * A files task whose files have not all reached this phone yet: not uploaded, or uploaded and
     * not yet received. The watcher still owes it a fetch and an announcement, so a `check` must
     * not forget it (ADR 0080), the way it leaves a page still on its way alone.
     */
    val filesPending: Boolean get() = deliveredFiles.any { !it.received && !it.gone }

    companion object {
        const val QUEUED = "queued"
        const val NEEDS_MACHINE = "needs_machine"
        const val RUNNING = "running"
        const val CANCEL_REQUESTED = "cancel_requested"
        const val DONE = "done"
        const val FAILED = "failed"
        const val NEEDS_CONFIRMATION = "needs_confirmation"
        const val CANCELLED = "cancelled"
        const val KIND_ASK = "ask"
        const val KIND_WORKFLOW = "workflow"
        const val SESSION_SEND_PREFIX = "Send this message to your Claude session "

        /** States after which nothing more happens to the task. A yes to a question is a NEW task. */
        val FINISHED = setOf(DONE, FAILED, NEEDS_CONFIRMATION, CANCELLED)
    }
}

/**
 * What `POST tasks/` and `POST tasks/{id}/assign/` answer. [machine] null means unaddressed. A
 * workflow run also names its [workflow] and the [asks] it stops at for Kevin's yes.
 */
data class ClaudeCreated(
    val id: Int,
    val status: String,
    val machine: ClaudeMachineRef?,
    val workflow: String? = null,
    val asks: List<String> = emptyList(),
)

data class ClaudeMachineRef(val name: String, val state: String, val lastSeenAt: Instant?)

/** What `POST tasks/` takes. [deliver] is `email_self` only when Kevin named his own email. */
data class ClaudeTaskDraft(
    val request: String,
    val machine: String?,
    val parent: Int?,
    val origin: String,
    val deliver: String?,
    val confirms: Boolean,
    /** Kevin's phrase naming a workflow (`action: "workflow"`); the engine resolves it. Else null. */
    val workflow: String? = null,
) {
    companion object {
        const val ORIGIN_NAMED = "named"
        const val ORIGIN_OFFERED = "offered"

        /** The engine's own: a workflow's scheduled run (or the memory review). Never sent by a client. */
        const val ORIGIN_SCHEDULE = "schedule"
        const val DELIVER_EMAIL_SELF = "email_self"

        /** The result as one web page, opened in LEGION's browser (ticket 09). Never the work laptop. */
        const val DELIVER_PHONE = "phone"

        /** The files Kevin named, to his phone, opened there (ADR 0080). Never the work laptop. */
        const val DELIVER_FILES = "files"
    }
}

/** What `POST tasks/{id}/send-file/` answers. */
data class ClaudeFileRequest(val fileId: Int, val requested: Boolean, val uploaded: Boolean, val detail: String)

/**
 * What a call to the Claude session API did. Four states, because four different sentences follow
 * (the bought log's shape, `purchases/PurchasesBackend.kt`):
 *
 * - [Ok]: a 2xx came back and decoded. The ONLY state a send may be reported from.
 * - [Unreachable]: nothing was sent.
 * - [Refused]: the engine said no, in its own words; [status] tells a 404 from a 409.
 * - [Unconfirmed]: a 2xx whose body did not decode. A send MAY have landed.
 */
sealed interface ClaudeOutcome<out T> {
    data class Ok<T>(val value: T) : ClaudeOutcome<T>
    data class Unreachable(val sentence: String) : ClaudeOutcome<Nothing>
    data class Refused(val sentence: String, val status: Int = 0) : ClaudeOutcome<Nothing>
    data class Unconfirmed(val sentence: String) : ClaudeOutcome<Nothing>
}

/** A failed outcome re-typed for a caller with a different success type. Never called on [ClaudeOutcome.Ok]. */
fun ClaudeOutcome<*>.asFailure(): ClaudeOutcome<Nothing> = when (this) {
    is ClaudeOutcome.Unreachable -> this
    is ClaudeOutcome.Refused -> this
    is ClaudeOutcome.Unconfirmed -> this
    is ClaudeOutcome.Ok -> error("asFailure called on an Ok outcome")
}

/**
 * The seam [ClaudeSessionController] talks through. The one implementation is
 * [com.kevin.legion.backend.engine.DjangoClaudeSessionBackend]; the interface exists because the
 * tests need a fake that is unreachable, refusing or ok on demand.
 */
interface ClaudeSessionBackend {
    suspend fun status(): ClaudeOutcome<ClaudeStatus>
    suspend fun tasks(limit: Int): ClaudeOutcome<List<ClaudeTask>>
    suspend fun task(id: Int): ClaudeOutcome<ClaudeTask>
    suspend fun create(draft: ClaudeTaskDraft): ClaudeOutcome<ClaudeCreated>
    suspend fun assign(taskId: Int, machine: String): ClaudeOutcome<ClaudeCreated>
    suspend fun sendFile(taskId: Int, fileId: Int): ClaudeOutcome<ClaudeFileRequest>

    /** `GET tasks/{id}/files/{file_id}/`: the bytes of a file the laptop uploaded. */
    suspend fun download(taskId: Int, fileId: Int): ClaudeOutcome<ByteArray>

    /**
     * `POST tasks/{id}/files/{file_id}/received/`: this phone has a delivered file, so the engine
     * deletes its copy now rather than at 24 h (ADR 0080).
     */
    suspend fun received(taskId: Int, fileId: Int): ClaudeOutcome<Unit>

    /** `GET tasks/?origin=&status=`: the household's tasks filtered, newest first (ticket 06's poll). */
    suspend fun tasksWhere(origin: String, status: String, limit: Int): ClaudeOutcome<List<ClaudeTask>>

    /** `GET workflows/`: every machine's workflows with their last run (ticket 03). */
    suspend fun workflows(): ClaudeOutcome<List<ClaudeWorkflow>>

    /** `POST workflows/run/`: one run of the workflow named exactly [name] (the screen's Run). */
    suspend fun runWorkflow(machine: String?, name: String, params: String?): ClaudeOutcome<ClaudeCreated>
}
