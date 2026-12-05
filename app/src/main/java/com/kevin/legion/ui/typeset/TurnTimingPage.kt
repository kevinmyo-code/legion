@file:Suppress("TooManyFunctions") // one composable per line of the readout, and the words for each value

package com.kevin.legion.ui.typeset

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.kevin.legion.R
import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.ui.assistant.EarlierTurn
import com.kevin.legion.ui.assistant.TurnReadout
import com.kevin.legion.ui.assistant.TurnReadout.Counter
import com.kevin.legion.ui.assistant.TurnReadout.Detail
import com.kevin.legion.ui.assistant.TurnReadout.FirstSoundLine
import com.kevin.legion.ui.assistant.TurnReadouts
import com.kevin.legion.ui.assistant.TurnTimingUi
import com.kevin.legion.ui.theme.soft.LocalTypesetEdition
import com.kevin.legion.ui.theme.soft.SoftColors
import com.kevin.legion.ui.theme.soft.TypesetEdition
import com.kevin.legion.ui.theme.soft.TypesetType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The turn-timing readout (Settings > Assistant > Show turn timing; `.scratch/lab/turn-timing/c-counter.html`,
 * prototype C): the reply's caption, shrunk, then one big counter from the end of his speech that
 * stops when the answer's first word is heard, the first sound on its own ruled line, where the time went, and
 * one line for each older turn at the foot. Every figure is the phone's own measurement
 * ([TurnTiming]); one it did not take is a dash. The accent is only for a cut, a retry, a fallback or
 * a failure, always with the words.
 *
 * [clock] is the wall clock (the record's own), read once a frame for the live counter.
 */
@Composable
internal fun ColumnScope.TurnTimingPage(
    timing: TurnTimingUi,
    caption: String?,
    clock: () -> Long = System::currentTimeMillis,
) {
    // The caption at the size the cards page gives it (14): the A25 has no height to spare here.
    Text(
        caption.orEmpty(),
        style = TypesetType.small,
        color = SoftColors.text,
        minLines = CAPTION_LINES,
        maxLines = CAPTION_LINES,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    // Column measures its children in order, so when a long turn does not fit, the older turns at the
    // foot give way first and the counter never does.
    Column(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
        HorizontalDivider(thickness = 1.dp, color = SoftColors.text)
        val latest = timing.latest
        if (latest == null) {
            Text(
                stringResource(R.string.turn_timing_starts_next),
                style = TypesetType.body,
                color = SoftColors.text2,
                modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            key(latest.id) {
                CounterBlock(latest, clock)
                FirstSoundBlock(latest.firstSound)
                latest.split?.let { SplitTable(it) }
            }
        }
        Spacer(Modifier.weight(1f))
        timing.earlier.forEach { EarlierLine(it) }
    }
}

@Composable
private fun CounterBlock(r: TurnReadout, clock: () -> Long) {
    val counter = r.counter
    val (labelRes, whatRes) = counterWords(r)
    val label = stringResource(labelRes)
    val what = stringResource(whatRes)
    val figure = (counter as? Counter.Answer)?.ms
    val spokenFigure = spoken(figure)
    // Live, the counter says its label and stage once and never its ticking number; stopped, all of it.
    val description = when (counter) {
        is Counter.Running -> stringResource(R.string.turn_timing_a11y_pair, label, what)
        else -> stringResource(R.string.turn_timing_a11y_counter, label, spokenFigure, what)
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).clearAndSetSemantics { contentDescription = description },
    ) {
        Text(label.uppercase(Locale.US), style = LABEL, color = SoftColors.text2)
        Row {
            val color = if (counter is Counter.Running) SoftColors.text2 else SoftColors.text
            val style = COUNTER.copy(color = color)
            if (counter is Counter.Running) {
                LiveFigure(r.zeroAtMs, clock, style, Modifier.alignByBaseline())
            } else {
                Text(seconds(figure), style = style, modifier = Modifier.alignByBaseline())
            }
            // No unit after a dash: "no answer" is not a number of seconds.
            if (counter is Counter.Running || figure != null) {
                Text(
                    stringResource(R.string.turn_timing_unit),
                    style = UNIT.copy(color = color),
                    modifier = Modifier.alignByBaseline().padding(start = 6.dp),
                )
            }
        }
        Text(what, style = ITALIC_BODY, color = SoftColors.text2)
    }
    r.flags.forEach { Text(flagWords(it), style = TypesetType.small, color = SoftColors.caution) }
}

/** The counter's label and the line under it, as string resources. */
private fun counterWords(r: TurnReadout): Pair<Int, Int> {
    val fromSpeech = r.origin == TurnReadout.Origin.SPEECH_END
    return when (val counter = r.counter) {
        is Counter.Running ->
            (if (fromSpeech) R.string.turn_timing_since_speech else R.string.turn_timing_since_decision) to
                STAGES.getValue(counter.stage)
        is Counter.Answer -> R.string.turn_timing_answer_label to
            (if (fromSpeech) R.string.turn_timing_from_speech else R.string.turn_timing_from_decision)
        is Counter.NoAnswer -> R.string.turn_timing_no_answer_label to NO_ANSWER.getValue(counter.why)
    }
}

/**
 * The running figure: the wall clock read on each frame, minus the turn's zero. Never an increment of
 * its own. In tenths and held back by [RUNNING_HOLD_MS], so it never shows more than the figure it
 * stops on: the answer's heard mark reaches the screen a poll and a frame or two after it was taken.
 */
@Composable
internal fun LiveFigure(zeroAtMs: Long, clock: () -> Long, style: TextStyle, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(zeroAtMs) {
        while (true) withFrameMillis { now = clock() }
    }
    Text(runningSeconds(now - zeroAtMs), style = style, modifier = modifier)
}

/** The running counter's text for [elapsedMs]: tenths, rounded down, [RUNNING_HOLD_MS] behind. */
internal fun runningSeconds(elapsedMs: Long): String {
    val tenths = (elapsedMs - RUNNING_HOLD_MS).coerceAtLeast(0) / MS_PER_TENTH
    return String.format(Locale.US, "%.1f", tenths / TENTHS_PER_S)
}

@Composable
private fun FirstSoundBlock(line: FirstSoundLine) {
    val what = when (line) {
        is FirstSoundLine.Heard -> stringResource(KINDS.getValue(line.kind))
        is FirstSoundLine.WasTheAnswer -> stringResource(R.string.turn_timing_first_was_answer)
        FirstSoundLine.NothingYet -> stringResource(R.string.turn_timing_first_nothing_yet)
        FirstSoundLine.NotMeasured -> stringResource(R.string.turn_timing_first_not_measured)
    }
    val ms = when (line) {
        is FirstSoundLine.Heard -> line.ms
        is FirstSoundLine.WasTheAnswer -> line.ms
        else -> null
    }
    val figure = when {
        ms != null -> seconds(ms) + " " + stringResource(R.string.turn_timing_unit)
        line == FirstSoundLine.NotMeasured -> DASH
        else -> ""
    }
    val label = stringResource(R.string.turn_timing_first_sound)
    val description = if (ms != null) {
        stringResource(R.string.turn_timing_a11y_counter, label, spoken(ms), what)
    } else {
        stringResource(R.string.turn_timing_a11y_pair, label, what)
    }
    HorizontalDivider(Modifier.padding(top = 10.dp), thickness = 1.dp, color = SoftColors.barRule)
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label.uppercase(Locale.US), style = LABEL, color = SoftColors.text2)
            Text(what, style = TypesetType.smallItalic, color = SoftColors.text2)
        }
        Text(figure, style = TypesetType.fig, color = SoftColors.text)
    }
}

@Composable
private fun SplitTable(s: TurnReadout.Split) {
    // Which rows are a model round or a tool under "thinking": they give way first (12-05 fit review).
    val detail = listOf(false, false, false) + s.thinkingDetail.map { true } + listOf(false, false)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        // Measured after the answer row and the path line, in what they leave: on a short window these
        // rows give way whole, and the answer row and the path line never do.
        GiveWayRows(detail, Modifier.weight(1f, fill = false)) {
            SplitRow(stringResource(R.string.turn_timing_row_deciding), s.deciding)
            SplitRow(stringResource(R.string.turn_timing_row_transcript), s.transcript)
            SplitRow(stringResource(R.string.turn_timing_row_thinking), s.thinking)
            s.thinkingDetail.forEach { DetailRow(it) }
            SplitRow(stringResource(R.string.turn_timing_row_voice), s.voice)
            SplitRow(stringResource(R.string.turn_timing_row_rest), s.rest)
        }
        SplitRow(stringResource(R.string.turn_timing_row_answer), s.answerMs, sum = true)
        Text(
            pathWords(s.path),
            style = TypesetType.smallItalic,
            color = SoftColors.text2,
            modifier = Modifier.padding(start = 14.dp),
        )
    }
}

/**
 * [rows] in order, each whole or not at all. When they do not all fit, the rows marked in [detail]
 * go first, from the last up, then the others from the last up: no row is ever cut through. A row
 * left out is said in one line under the rest, so the rows shown are never read as the whole sum.
 * That line is placed only where it fits in the slot, and the slot clips to its bounds, so it never
 * draws over the answer row under it.
 */
@Composable
private fun GiveWayRows(detail: List<Boolean>, modifier: Modifier, rows: @Composable () -> Unit) {
    val leftOut: @Composable () -> Unit = {
        Text(
            stringResource(R.string.turn_timing_rows_left_out),
            style = TypesetType.smallItalic,
            color = SoftColors.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Layout(listOf(rows, leftOut), modifier.clipToBounds()) { (measurables, notes), constraints ->
        val each = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val placed = measurables.map { it.measure(each) }
        val note = notes.single().measure(each)
        val marked = placed.indices.partition { detail.getOrElse(it) { false } }
        var height = placed.sumOf { it.height }
        // When any row must go, the line that says so takes its room first.
        val room = if (height > constraints.maxHeight) constraints.maxHeight - note.height else constraints.maxHeight
        val dropped = mutableSetOf<Int>()
        for (i in marked.first.reversed() + marked.second.reversed()) {
            if (height <= room) break
            dropped += i
            height -= placed[i].height
        }
        if (dropped.isNotEmpty()) height += note.height
        val slot = constraints.constrainHeight(height)
        layout(constraints.constrainWidth(placed.maxOfOrNull { it.width } ?: 0), slot) {
            var y = 0
            placed.forEachIndexed { i, row ->
                if (i !in dropped) {
                    row.placeRelative(0, y)
                    y += row.height
                }
            }
            if (dropped.isNotEmpty() && y + note.height <= slot) note.placeRelative(0, y)
        }
    }
}

@Composable
private fun SplitRow(label: String, ms: Long?, sum: Boolean = false) = Column {
    // One child, rule and row together, so a row that gives way ([GiveWayRows]) takes its rule with it.
    HorizontalDivider(thickness = 1.dp, color = if (sum) SoftColors.text else SoftColors.barRule)
    val weight = if (sum) FontWeight.SemiBold else FontWeight.Normal
    val description = stringResource(R.string.turn_timing_a11y_pair, label, spoken(ms))
    Row(
        // 2 dp, not more: with the voice's own row and the one around it, the answer row must still fit the A25.
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clearAndSetSemantics { contentDescription = description },
    ) {
        Text(
            label,
            style = TypesetType.small.copy(fontWeight = weight),
            color = SoftColors.text,
            modifier = Modifier.weight(1f),
        )
        Text(
            withUnit(ms),
            style = FIGURES.copy(fontWeight = FontWeight.SemiBold),
            color = SoftColors.text,
        )
    }
}

@Composable
private fun DetailRow(d: Detail) {
    val (label, ms) = when (d) {
        is Detail.Round -> stringResource(
            if (d.drafted) R.string.turn_timing_sub_round_drafted else R.string.turn_timing_sub_round,
            d.round,
        ) to d.firstTokenMs
        // A read run before round 1 and not put in the turn is not the answer's source.
        is Detail.Tool -> {
            val name = if (d.used) d.name else stringResource(R.string.turn_timing_sub_tool_unused, d.name)
            name to d.ms
        }
        Detail.EngineRounds -> stringResource(R.string.turn_timing_sub_engine_rounds) to null
    }
    val description = stringResource(R.string.turn_timing_a11y_pair, label, spoken(ms))
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Text(
            label,
            style = TypesetType.smallItalic,
            color = SoftColors.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(seconds(ms), style = ITALIC_FIGURES, color = SoftColors.text2)
    }
}

@Composable
private fun EarlierLine(e: EarlierTurn) {
    val answer = if (e.answered) withUnit(e.answerMs) else null
    val first = e.firstSoundMs?.let { withUnitText(it) }
    val figures = when {
        answer == null -> stringResource(R.string.turn_timing_earlier_none)
        first == null -> stringResource(R.string.turn_timing_earlier_answer, answer)
        else -> stringResource(R.string.turn_timing_earlier_both, first, answer)
    }
    val timed = if (e.fromDecision && answer != null) {
        stringResource(R.string.turn_timing_earlier_from_decision, figures)
    } else {
        figures
    }
    // A flagged line names what went wrong: the accent is never the only sign.
    val flagged = e.flags.map { stringResource(SHORT.getValue(it::class)) }.distinct()
    val words = if (flagged.isEmpty()) {
        timed
    } else {
        stringResource(R.string.turn_timing_earlier_flagged, timed, flagged.joinToString(", "))
    }
    val time = remember(e.decidedAtMs) {
        CLOCK.format(Instant.ofEpochMilli(e.decidedAtMs).atZone(ZoneId.systemDefault()))
    }
    HorizontalDivider(thickness = 1.dp, color = SoftColors.barRule)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp)) {
        Text(time, style = FIGURES, color = SoftColors.text2)
        Spacer(Modifier.width(8.dp))
        Text(
            words,
            style = FIGURES,
            color = if (flagged.isEmpty()) SoftColors.text2 else SoftColors.caution,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun flagWords(f: TurnReadout.Flag): String {
    val (template, words) = when (f) {
        is TurnReadout.Flag.Retried -> R.string.turn_timing_flag_retried to RETRIED[f.what]
        is TurnReadout.Flag.FellBack -> R.string.turn_timing_flag_fell_back to FELL_BACK[f.what]
        is TurnReadout.Flag.Cut -> R.string.turn_timing_flag_cut to CUT[f.what]
        is TurnReadout.Flag.Failed -> R.string.turn_timing_flag_failed to FAILED[f.what]
    }
    // A token this build has no words for is still said, as the flag alone: never a raw token on screen.
    return words?.let { stringResource(template, stringResource(it)) } ?: stringResource(BARE.getValue(f::class))
}

@Composable
private fun pathWords(p: TurnReadout.Path): String {
    val path = when (p.answeredBy) {
        TurnTiming.AnswerPath.PHONE_LOOP ->
            stringResource(if (p.draftKept) R.string.turn_timing_path_phone_draft else R.string.turn_timing_path_phone)
        TurnTiming.AnswerPath.ENGINE -> stringResource(R.string.turn_timing_path_engine)
        TurnTiming.AnswerPath.PHONE_COMMAND -> stringResource(R.string.turn_timing_path_phone_command)
        null -> DASH
    }
    val speech = when (p.speech) {
        null -> DASH
        "cloud_draft" -> stringResource(R.string.turn_timing_speech_draft)
        else -> p.speech
    }
    return stringResource(R.string.turn_timing_path_line, path, speech, p.voice ?: DASH)
}

@Composable
private fun withUnit(ms: Long?): String = ms?.let { withUnitText(it) } ?: DASH

@Composable
private fun withUnitText(ms: Long): String = stringResource(R.string.turn_timing_seconds, seconds(ms))

@Composable
private fun spoken(ms: Long?): String =
    ms?.let { stringResource(R.string.turn_timing_seconds_spoken, seconds(it)) }
        ?: stringResource(R.string.turn_timing_not_measured)

/** Seconds to two places, or a dash for a value the phone did not measure. Never zero for unknown. */
internal fun seconds(ms: Long?): String = ms?.let { String.format(Locale.US, "%.2f", it / MS_PER_S) } ?: DASH

/** An en dash: the readout's mark for "not measured" (an em dash is never used in copy). */
internal const val DASH = "–"

private const val MS_PER_S = 1000.0
private const val MS_PER_TENTH = 100L
private const val TENTHS_PER_S = 10.0
private const val CAPTION_LINES = 2

/**
 * How far the running counter stays behind the clock: longer than the heard watch's poll plus the
 * frames it takes the mark to reach the screen, so the counter only ever rises to its final figure.
 */
internal const val RUNNING_HOLD_MS = 150L

/** Lining, tabular figures, so a column of numbers and the ticking counter hold still. */
private const val TABULAR = "lnum, tnum"

/** The hero size of the scale (92, Display cut), tabular so its digits do not jitter as it runs. */
private val COUNTER = TypesetType.time.copy(fontFeatureSettings = TABULAR)

/** The counter's unit: the scale's 34, regular. */
private val UNIT = TypesetType.fig.copy(fontWeight = FontWeight.Normal)

/** The prototype's small-caps labels: the body size (17), tracked like [TypesetType.caps], regular. */
private val LABEL = TypesetType.caps.copy(
    fontSize = TypesetType.body.fontSize,
    lineHeight = TypesetType.body.lineHeight,
    fontWeight = FontWeight.Normal,
)

private val FIGURES = TypesetType.small.copy(fontFeatureSettings = TABULAR)
private val ITALIC_FIGURES = TypesetType.smallItalic.copy(fontFeatureSettings = TABULAR)
private val ITALIC_BODY = TypesetType.body.copy(fontStyle = TypesetType.smallItalic.fontStyle)

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

private val STAGES = mapOf(
    TurnReadout.Stage.TRANSCRIBING to R.string.turn_timing_stage_transcribing,
    TurnReadout.Stage.THINKING to R.string.turn_timing_stage_thinking,
    TurnReadout.Stage.VOICING to R.string.turn_timing_stage_voicing,
)

private val NO_ANSWER = mapOf(
    TurnReadout.NoAnswerWhy.CUT to R.string.turn_timing_no_answer_cut,
    TurnReadout.NoAnswerWhy.FAILED to R.string.turn_timing_no_answer_failed,
    TurnReadout.NoAnswerWhy.UNANSWERED to R.string.turn_timing_no_answer_unanswered,
)

private val KINDS = mapOf(
    TurnReadout.SoundKind.ACKNOWLEDGEMENT to R.string.turn_timing_kind_ack,
    TurnReadout.SoundKind.WORKING_LINE to R.string.turn_timing_kind_working,
    TurnReadout.SoundKind.WAIT_LINE to R.string.turn_timing_kind_wait,
)

/** Each flag alone, for a token this build has no words for. */
private val BARE = mapOf(
    TurnReadout.Flag.Retried::class to R.string.turn_timing_bare_retried,
    TurnReadout.Flag.FellBack::class to R.string.turn_timing_bare_fell_back,
    TurnReadout.Flag.Cut::class to R.string.turn_timing_bare_cut,
    TurnReadout.Flag.Failed::class to R.string.turn_timing_bare_failed,
)

/** The one-word name of each flag, for an older turn's line. */
private val SHORT = mapOf(
    TurnReadout.Flag.Retried::class to R.string.turn_timing_short_retried,
    TurnReadout.Flag.FellBack::class to R.string.turn_timing_short_fell_back,
    TurnReadout.Flag.Cut::class to R.string.turn_timing_short_cut,
    TurnReadout.Flag.Failed::class to R.string.turn_timing_short_failed,
)

private val RETRIED: Map<String, Int> = mapOf(
    "transcript" to R.string.turn_timing_retried_transcript,
    "transcript_hedge" to R.string.turn_timing_retried_transcript_hedge,
    "voice" to R.string.turn_timing_retried_voice,
)

private val FELL_BACK: Map<String, Int> = mapOf(
    "voice_default" to R.string.turn_timing_fell_back_voice_default,
    "voice_model" to R.string.turn_timing_fell_back_voice_model,
    "voice_to_cloud" to R.string.turn_timing_fell_back_voice_to_cloud,
)

private val CUT: Map<String, Int> = mapOf(
    "barge_in" to R.string.turn_timing_cut_barge_in,
    "tap" to R.string.turn_timing_cut_tap,
    "speech_during_tools" to R.string.turn_timing_cut_speech_during_tools,
)

private val FAILED: Map<String, Int> = mapOf(
    "engine_lost" to R.string.turn_timing_failed_engine_lost,
    "voice_lost" to R.string.turn_timing_failed_voice_lost,
    "transcript" to R.string.turn_timing_failed_transcript,
)

/** Made-up turns for the previews and tests: a finished chat turn with two before it, and one still live. */
internal object TurnTimingSamples {
    private const val DECIDED = 1_000_000L

    val finishedChat = TurnTiming(
        id = 3, decisionAtMs = DECIDED, speechToDecisionMs = 340, voiceBackend = "cloud",
        transcriptAfterDecisionMs = 450, speechBackend = "cloud", path = TurnTiming.AnswerPath.PHONE_LOOP,
        thinking = listOf(TurnTiming.ModelRound(round = 1, firstTokenMs = 520)),
        firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ACK, heardAfterDecisionMs = 110),
        firstTextAfterDecisionMs = 1_000, voiceFirstAudioMs = 410, answerInHandAfterDecisionMs = 1_410,
        answerWrittenAfterDecisionMs = 1_412, answerHeardAfterDecisionMs = 1_460, replyEndAfterDecisionMs = 5_600,
        outcome = TurnTiming.Outcome.ANSWERED,
    )

    val live = TurnTiming(
        id = 4, decisionAtMs = DECIDED, speechToDecisionMs = 300, voiceBackend = "cloud",
        transcriptAfterDecisionMs = 400, speechBackend = "cloud", path = TurnTiming.AnswerPath.PHONE_LOOP,
        firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ACK, heardAfterDecisionMs = 100),
    )

    private val earlier = listOf(
        finishedChat.copy(id = 1, decisionAtMs = DECIDED - 60_000),
        finishedChat.copy(id = 2, decisionAtMs = DECIDED - 30_000, firstSound = null, cut = "barge_in"),
    )

    val finishedUi: TurnTimingUi = TurnReadouts.of(earlier + finishedChat)
    val liveUi: TurnTimingUi = TurnReadouts.of(earlier + finishedChat + live)

    /** The live turn, 0.9 s after its decision. */
    const val LIVE_NOW = DECIDED + 900
}

@Composable
private fun PreviewPage(night: Boolean, ui: TurnTimingUi) {
    val edition = if (night) TypesetEdition.NIGHT else TypesetEdition.DAY
    CompositionLocalProvider(LocalTypesetEdition provides edition) {
        TypesetPage {
            Column(Modifier.padding(horizontal = 16.dp)) {
                TurnTimingPage(
                    ui,
                    caption = "Most live one to two years. The giant Pacific octopus can reach about five.",
                    clock = { TurnTimingSamples.LIVE_NOW },
                )
            }
        }
    }
}

@Preview(name = "Turn timing, finished, day", widthDp = 384, heightDp = 640)
@Composable
private fun TurnTimingFinishedDayPreview() = PreviewPage(night = false, TurnTimingSamples.finishedUi)

@Preview(name = "Turn timing, finished, night", widthDp = 384, heightDp = 640)
@Composable
private fun TurnTimingFinishedNightPreview() = PreviewPage(night = true, TurnTimingSamples.finishedUi)

@Preview(name = "Turn timing, live, day", widthDp = 384, heightDp = 640)
@Composable
private fun TurnTimingLiveDayPreview() = PreviewPage(night = false, TurnTimingSamples.liveUi)

@Preview(name = "Turn timing, live, night", widthDp = 384, heightDp = 640)
@Composable
private fun TurnTimingLiveNightPreview() = PreviewPage(night = true, TurnTimingSamples.liveUi)
