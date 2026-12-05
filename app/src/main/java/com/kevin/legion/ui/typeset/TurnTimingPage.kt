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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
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
 * stops on the answer's first audio, the first sound on its own ruled line, where the time went, and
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
            if (counter !is Counter.NoAnswer) {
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

/** The running figure: the wall clock read on each frame, minus the turn's zero. Never an increment of its own. */
@Composable
internal fun LiveFigure(zeroAtMs: Long, clock: () -> Long, style: TextStyle, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(zeroAtMs) {
        while (true) withFrameMillis { now = clock() }
    }
    Text(seconds((now - zeroAtMs).coerceAtLeast(0)), style = style, modifier = modifier)
}

@Composable
private fun FirstSoundBlock(line: FirstSoundLine) {
    val what = when (line) {
        is FirstSoundLine.Heard -> stringResource(KINDS.getValue(line.kind))
        FirstSoundLine.WasTheAnswer -> stringResource(R.string.turn_timing_first_was_answer)
        FirstSoundLine.NothingYet -> stringResource(R.string.turn_timing_first_nothing_yet)
        FirstSoundLine.NotMeasured -> stringResource(R.string.turn_timing_first_not_measured)
    }
    val figure = when (line) {
        is FirstSoundLine.Heard -> seconds(line.ms) + " " + stringResource(R.string.turn_timing_unit)
        FirstSoundLine.NotMeasured -> DASH
        else -> ""
    }
    val label = stringResource(R.string.turn_timing_first_sound)
    val description = when (line) {
        is FirstSoundLine.Heard -> stringResource(R.string.turn_timing_a11y_counter, label, spoken(line.ms), what)
        else -> stringResource(R.string.turn_timing_a11y_pair, label, what)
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
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        SplitRow(stringResource(R.string.turn_timing_row_deciding), s.deciding)
        SplitRow(stringResource(R.string.turn_timing_row_transcript), s.transcript)
        SplitRow(stringResource(R.string.turn_timing_row_thinking), s.thinking)
        s.thinkingDetail.forEach { DetailRow(it) }
        SplitRow(stringResource(R.string.turn_timing_row_voice), s.voice)
        SplitRow(stringResource(R.string.turn_timing_row_answer), s.answerMs, sum = true)
        Text(
            pathWords(s.path),
            style = TypesetType.smallItalic,
            color = SoftColors.text2,
            modifier = Modifier.padding(start = 14.dp),
        )
    }
}

@Composable
private fun SplitRow(label: String, ms: Long?, sum: Boolean = false) {
    HorizontalDivider(thickness = 1.dp, color = if (sum) SoftColors.text else SoftColors.barRule)
    val weight = if (sum) FontWeight.SemiBold else FontWeight.Normal
    val description = stringResource(R.string.turn_timing_a11y_pair, label, spoken(ms))
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clearAndSetSemantics { contentDescription = description },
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
        is Detail.Round -> stringResource(R.string.turn_timing_sub_round, d.round) to d.firstTokenMs
        is Detail.Tool -> d.name to d.ms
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
    val answer = e.answerMs?.let { withUnitText(it) }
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
    // A token this build has no words for is shown as the token: still said, never dropped.
    return stringResource(template, words?.let { stringResource(it) } ?: f.what)
}

@Composable
private fun pathWords(p: TurnReadout.Path): String {
    val path = when (p.answeredBy) {
        TurnTiming.AnswerPath.PHONE_LOOP ->
            stringResource(if (p.draftKept) R.string.turn_timing_path_phone_draft else R.string.turn_timing_path_phone)
        TurnTiming.AnswerPath.ENGINE -> stringResource(R.string.turn_timing_path_engine)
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
private const val CAPTION_LINES = 2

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
    "voice_to_cloud" to R.string.turn_timing_fell_back_voice_to_cloud,
)

private val CUT: Map<String, Int> = mapOf(
    "barge_in" to R.string.turn_timing_cut_barge_in,
    "tap" to R.string.turn_timing_cut_tap,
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
        rounds = listOf(TurnTiming.ModelRound(round = 1, firstTokenMs = 520)),
        firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ACK, heardAfterDecisionMs = 110),
        firstTextAfterDecisionMs = 1_000, voiceFirstAudioMs = 410, answerInHandAfterDecisionMs = 1_410,
        answerAfterDecisionMs = 1_460, replyEndAfterDecisionMs = 5_600, outcome = TurnTiming.Outcome.ANSWERED,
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
