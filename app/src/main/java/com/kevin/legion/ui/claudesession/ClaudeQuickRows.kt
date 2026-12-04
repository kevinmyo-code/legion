package com.kevin.legion.ui.claudesession

import com.kevin.legion.claude.ClaudeOutcome
import com.kevin.legion.claude.ClaudeOverview
import com.kevin.legion.claude.ClaudeSessionController
import com.kevin.legion.claude.ClaudeTask
import com.kevin.legion.claude.ClaudeWording
import com.kevin.legion.claude.LaptopHealthWording
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * The task dialog over the app (Kevin 2026-11-04): the request in a few words, the machine, the
 * status in words, the current step, the kept steps, and once finished the summary or the question.
 * [unavailable] is the last read's failure in words; the task drawn is then the last one read.
 */
data class ClaudeTaskModalUi(
    val taskId: Int,
    val request: String,
    val machineText: String,
    val statusText: String,
    val currentStep: String?,
    val steps: List<StepRowUi>,
    /** "Summary: ..." or "Question: ..." once finished; null while it runs. */
    val outcome: String?,
    /** What to do next when the task is waiting on Kevin, in words; null otherwise. */
    val nextStep: String?,
    val finished: Boolean,
    val unavailable: String? = null,
)

/**
 * One task as a row: what it is doing, its status in words and its age. The header's Claude sheet
 * drew these until LAB-517 T2; the Lab draws them under the machine they belong to, and a tap
 * opens the task dialog.
 */
data class ClaudeTaskRowUi(val taskId: Int, val doing: String, val statusText: String, val age: String)

/**
 * Pure: the engine's rows to the task dialog and to a task's row ([taskRow]). Every status word
 * from [ClaudeSessionRows]. The header's Claude sheet was here until LAB-517 T2, which put the Lab
 * behind the header button instead. Its task rows moved to the Lab: his newest tasks of any status,
 * each under the machine it belongs to or "No machine", each opening the task dialog
 * (`ui.lab.LabRows.places`). This comment said "its task row moved to the Lab" while the Lab drew
 * running tasks only (T2 review 2: a queued, waiting or finished task had no row and no tap).
 */
object ClaudeQuickRows {
    const val REQUEST_WORDS = 10
    private val WHITESPACE = Regex("""\s+""")
    private const val NEXT_ANSWER =
        "Nothing on its ask list has run. Answer by voice or on the Claude sessions screen."
    private const val NEXT_MACHINE = "Nothing has run. Pick a machine by voice or on the Claude sessions screen."

    /** The first [REQUEST_WORDS] words, with "..." when more were said. */
    fun fewWords(request: String): String {
        val words = request.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        val shown = words.take(REQUEST_WORDS).joinToString(" ")
        return if (words.size <= REQUEST_WORDS) shown else "$shown..."
    }

    fun modal(t: ClaudeTask, wording: ClaudeWording): ClaudeTaskModalUi = ClaudeTaskModalUi(
        taskId = t.id,
        request = fewWords(t.request),
        machineText = t.machine?.let { "On the $it" } ?: "No machine picked yet",
        statusText = ClaudeSessionRows.statusText(t),
        currentStep = currentStep(t),
        steps = ClaudeSessionRows.steps(t.steps, wording),
        outcome = outcome(t),
        nextStep = when (t.status) {
            ClaudeTask.NEEDS_CONFIRMATION -> NEXT_ANSWER
            ClaudeTask.NEEDS_MACHINE -> NEXT_MACHINE
            else -> null
        },
        finished = t.isFinished,
    )

    /** The live step while it runs, else null. */
    private fun currentStep(t: ClaudeTask): String? {
        val running = t.status == ClaudeTask.RUNNING || t.status == ClaudeTask.CANCEL_REQUESTED
        return if (running) t.progress?.takeIf(String::isNotBlank) ?: t.latestStep else null
    }

    /** "Summary: ..." or "Question: ..." once finished; null while it runs or waits. */
    private fun outcome(t: ClaudeTask): String? {
        val summary = t.summary?.trim()?.takeIf { it.isNotEmpty() }
        val question = t.question?.trim()?.takeIf { it.isNotEmpty() }
        return when (t.status) {
            ClaudeTask.NEEDS_CONFIRMATION -> "Question: " + (question ?: summary ?: "it needs your yes.")
            ClaudeTask.DONE, ClaudeTask.FAILED, ClaudeTask.CANCELLED ->
                summary?.let { "Summary: $it" } ?: question?.let { "Question: $it" } ?: "No summary was given."
            else -> null
        }
    }

    /** The sheet's task row: the live step while it runs, else the request in a few words. */
    fun taskRow(t: ClaudeTask, wording: ClaudeWording): ClaudeTaskRowUi {
        val step = if (t.status == ClaudeTask.RUNNING) currentStep(t) else null
        val doing = step ?: fewWords(t.request)
        return ClaudeTaskRowUi(t.id, doing, ClaudeSessionRows.statusText(t), wording.age(t.createdAt))
    }

    /** "Alienware: online, CPU 61 C, ..." for each machine that sends health. */
    fun laptops(o: ClaudeOverview, wording: ClaudeWording): List<String> =
        o.status.machines.mapNotNull { LaptopHealthWording.summary(it, wording) }

    /**
     * Reads task [id] every [every] and emits each outcome, until the task is finished and has no
     * page still on its way. Cold: it reads only while collected, so the dialog polls only while it
     * is drawn and the app is started.
     */
    fun follow(
        controller: ClaudeSessionController,
        id: Int,
        every: Duration,
    ): Flow<ClaudeOutcome<ClaudeTask>> = flow {
        while (true) {
            val out = controller.task(id)
            emit(out)
            val settled = out is ClaudeOutcome.Ok && out.value.isFinished &&
                !out.value.pagePending && !out.value.filesPending
            if (settled) break
            delay(every.toMillis())
        }
    }
}
