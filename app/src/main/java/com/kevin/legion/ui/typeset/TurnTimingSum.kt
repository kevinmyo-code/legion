@file:Suppress("TooManyFunctions") // the bar, its legend, the rows under it, and the arithmetic for each

package com.kevin.legion.ui.typeset

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevin.legion.R
import com.kevin.legion.ui.theme.soft.SoftColors
import com.kevin.legion.ui.theme.soft.TypesetType

/*
 * The sum on the turn-timing page (`.scratch/lab/turn-timing-fit/b.html`, prototype B): one bar whose
 * whole width is the answer, cut into the five measured parts, numbered 1 to 5; a legend that gives each
 * part's words and figure and ends "= answer"; then the rows under thinking two to a line, and the path.
 * Every width is a measured time. A part the phone did not measure is drawn hatched with its number and
 * never given a width of its own.
 */

/** One span of the bar: a measured part, the parts not measured, or the time so far of a live turn. */
internal data class BarSpan(val kind: Kind, val numbers: List<Int>, val ms: Long?) {
    enum class Kind { PART, UNKNOWN, RUNNING }
}

/**
 * The bar's spans for the five parts in order ([parts], null where not measured). A measured part is
 * its own span; the parts not measured share one hatched span where the first of them falls, carrying
 * all their numbers. Its time is the [answerMs] less the measured parts only when more than one part is
 * missing (their time together, a measurement); one missing part is never given a figure by subtraction.
 * Live, a part not yet marked is still to come, not missing: only the decision's part can be missing for
 * good, and a running span takes the time so far.
 */
internal fun barSpans(parts: List<Long?>, answerMs: Long?, live: Boolean): List<BarSpan> {
    val missing = parts.indices.filter { parts[it] == null && (!live || it == 0) }
    val known = parts.sumOf { it ?: 0L }
    val together = answerMs?.minus(known)?.takeIf { it > 0 && missing.size > 1 }
    return buildList {
        parts.forEachIndexed { i, ms ->
            if (i == missing.firstOrNull()) add(BarSpan(BarSpan.Kind.UNKNOWN, missing.map { it + 1 }, together))
            if (ms != null && ms > 0) add(BarSpan(BarSpan.Kind.PART, listOf(i + 1), ms))
        }
        if (live) add(BarSpan(BarSpan.Kind.RUNNING, emptyList(), null))
    }
}

/**
 * Each span's width in px. Timed spans share [widthPx], less the stubs, in proportion to their times,
 * cut by cumulative rounding so they add up to it exactly. A span with no time is a stub [stubPx] wide,
 * room for its numbers and nothing more, and so is a missing-parts span too narrow to show them.
 * [runningMs] is the running span's time; live, the scale never drops under [LIVE_FLOOR_MS].
 */
internal fun spanWidths(spans: List<BarSpan>, runningMs: Long, widthPx: Int, stubPx: (BarSpan) -> Int): List<Int> {
    val timed = spans.map { if (it.kind == BarSpan.Kind.RUNNING) runningMs else it.ms }
    val first = tile(spans, timed, widthPx, stubPx)
    val narrow = spans.indices.filter { spans[it].kind == BarSpan.Kind.UNKNOWN && first[it] < stubPx(spans[it]) }
    if (narrow.isEmpty()) return first
    return tile(spans, timed.mapIndexed { i, t -> t.takeIf { i !in narrow } }, widthPx, stubPx)
}

private fun tile(spans: List<BarSpan>, timed: List<Long?>, widthPx: Int, stubPx: (BarSpan) -> Int): List<Int> {
    val stubs = spans.mapIndexed { i, s -> if (timed[i] == null) stubPx(s) else 0 }
    val room = (widthPx - stubs.sum()).coerceAtLeast(0).toLong()
    val sum = timed.sumOf { it ?: 0L }
    val scale = if (spans.any { it.kind == BarSpan.Kind.RUNNING }) maxOf(sum, LIVE_FLOOR_MS) else sum
    var done = 0L
    var x = 0
    return timed.mapIndexed { i, t ->
        if (t == null) {
            stubs[i]
        } else {
            done += t
            val end = if (scale > 0) (room * done / scale).toInt() else 0
            (end - x).also { x = end }
        }
    }
}

/**
 * Each part as the legend shows it, in ms to the hundredth of a second ([parts] in ms, null where not
 * measured or not marked yet). When [answerMs] is measured and the measured parts alone add up to it,
 * the figures shown add up to the answer shown and a part not measured stays null: each part is cut down
 * to its hundredth, and the hundredths still owed go one each to the parts with the most cut off, the
 * earlier part first on a tie. No part shown is then a hundredth or more from its measured time, and a
 * zero stays zero. Otherwise there is no sum to keep, and each part is its own rounding.
 */
internal fun shownParts(parts: List<Long?>, answerMs: Long?): List<Long?> {
    if (answerMs == null || parts.sumOf { it ?: 0L } != answerMs) {
        return parts.map { it?.let(::toHundredth) }
    }
    val cut = parts.map { (it ?: 0L) % MS_PER_HUNDREDTH }
    val owed = (toHundredth(answerMs) - answerMs + cut.sum()) / MS_PER_HUNDREDTH
    val raised = parts.indices.filter { parts[it] != null }.sortedByDescending { cut[it] }.take(owed.toInt()).toSet()
    return parts.mapIndexed { i, ms -> ms?.let { it - cut[i] + if (i in raised) MS_PER_HUNDREDTH else 0L } }
}

/** [ms] to the nearest hundredth of a second, a half up: as the page's two-place figures round it. */
private fun toHundredth(ms: Long): Long = (ms + MS_PER_HUNDREDTH / 2) / MS_PER_HUNDREDTH * MS_PER_HUNDREDTH

private const val MS_PER_HUNDREDTH = 10L

/**
 * Cells two to a line in reading order, the left ones in one column [Pairing.column] wide, where the
 * pair fits [width] with [gap] between; a pair that does not fit goes one cell to a line, the widest
 * pair first. [widths] are the cells' natural widths.
 */
internal fun pairLines(widths: List<Int>, width: Int, gap: Int): Pairing {
    val pairs = widths.indices.chunked(2)
    val paired = pairs.map { it.size == 2 }.toMutableList()
    fun both() = pairs.indices.filter { paired[it] }
    fun column() = both().maxOfOrNull { widths[pairs[it][0]] } ?: 0
    while (both().isNotEmpty() && column() + gap + both().maxOf { widths[pairs[it][1]] } > width) {
        paired[both().maxBy { widths[pairs[it][0]] + widths[pairs[it][1]] }] = false
    }
    val lines = pairs.flatMapIndexed { i, pair -> if (paired[i]) listOf(pair) else pair.map { listOf(it) } }
    return Pairing(lines, column())
}

internal data class Pairing(val lines: List<List<Int>>, val column: Int)

/**
 * Which lines give way so the rest fit [room], each whole or not at all: the earlier turns first, oldest
 * first; then the lines under thinking from the last up; then the legend's lines from the last up. A
 * line ranked [STAYS] never does. When a part's line goes, the line saying rows were left out ([note]
 * high) takes its room, so the lines shown are never read as the whole sum.
 */
internal fun giveWay(heights: List<Int>, ranks: List<Int>, room: Int, note: Int): Set<Int> {
    fun ranked(rank: Int) = ranks.indices.filter { ranks[it] == rank }
    val order = ranked(EARLIER) + ranked(UNDER_THINKING).reversed() + ranked(LEGEND).reversed()
    var total = heights.sum()
    var noted = false
    val dropped = mutableSetOf<Int>()
    for (i in order) {
        if (total <= room) break
        dropped += i
        total -= heights[i]
        if (ranks[i] != EARLIER && !noted) {
            noted = true
            total += note
        }
    }
    return dropped
}

/** How readily a line gives way ([giveWay]). */
internal const val STAYS = 0
internal const val EARLIER = 1
internal const val UNDER_THINKING = 2
internal const val LEGEND = 3

/** The bar's last stretch while the turn runs: a turn's first half-second does not fill it. */
internal const val LIVE_FLOOR_MS = 1_500L

/** The wall clock read once a frame, for as long as [key] holds: a live figure's only source of time. */
@Composable
internal fun rememberFrameClock(key: Long, clock: () -> Long): LongState {
    val now = remember { mutableLongStateOf(clock()) }
    LaunchedEffect(key) {
        while (true) withFrameMillis { now.longValue = clock() }
    }
    return now
}

/**
 * The bar. Stopped, its whole width is the answer; live, it grows with the time so far (read in the
 * layout pass, held back as the counter is), hatched where no part is marked yet. It says nothing to
 * the screen reader: the legend says every part in words.
 */
@Composable
internal fun SumBar(parts: List<Long?>, answerMs: Long?, live: LiveClock?, modifier: Modifier = Modifier) {
    val spans = barSpans(parts, answerMs, live != null)
    val known = parts.sumOf { it ?: 0L }
    val inks = Inks(SoftColors.text, SoftColors.text2, SoftColors.barRule)
    Layout(
        content = { spans.forEach { BarSegment(it, inks) } },
        modifier = modifier.fillMaxWidth().height(BAR_HEIGHT).testTag(BAR_TAG),
    ) { segments, constraints ->
        val running = live?.let { (heldMs(it.now.longValue - it.zeroAtMs) - known).coerceAtLeast(0L) } ?: 0L
        val chip = CHIP_SIZE.roundToPx() + CHIP_PAD.roundToPx()
        val widths = spanWidths(spans, running, constraints.maxWidth) { chip * it.numbers.size + chip / 2 }
        val placed = segments.mapIndexed { i, s -> s.measure(Constraints.fixed(widths[i], constraints.maxHeight)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            var x = 0
            placed.forEach {
                it.place(x, 0)
                x += it.width
            }
        }
    }
}

/** A live turn's zero and the frame clock that moves its bar. */
internal class LiveClock(val zeroAtMs: Long, val now: LongState)

private class Inks(val ink: Color, val meta: Color, val rule: Color)

/** One span: its fill, and its numbers where there is room for every one of them. */
@Composable
private fun BarSegment(span: BarSpan, inks: Inks) {
    Layout(
        content = { span.numbers.forEach { NumberChip(it) } },
        modifier = Modifier.testTag(segmentTag(span)).clipToBounds().drawBehind { drawSpan(span, inks) },
    ) { chips, constraints ->
        val pad = CHIP_PAD.roundToPx()
        val placed = chips.map { it.measure(Constraints()) }
        val need = placed.sumOf { it.width + pad } + pad + SEGMENT_GAP.roundToPx()
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (need <= constraints.maxWidth) {
                var x = pad
                placed.forEach {
                    it.place(x, (constraints.maxHeight - it.height) / 2)
                    x += it.width + pad
                }
            }
        }
    }
}

/** The test tag of a span: one part's number, or what kind of span it is. */
internal fun segmentTag(span: BarSpan): String = when (span.kind) {
    BarSpan.Kind.PART -> "$BAR_TAG-part-${span.numbers.single()}"
    BarSpan.Kind.UNKNOWN -> "$BAR_TAG-unknown"
    BarSpan.Kind.RUNNING -> "$BAR_TAG-running"
}

/**
 * Tone and pattern of ink, never the accent: 1 ink, 2 meta, 3 ruled across, 4 a rule-tone box, 5 an
 * empty box; not measured, or not marked yet, hatched in meta. A paper gap ends each span.
 */
private fun DrawScope.drawSpan(span: BarSpan, inks: Inks) {
    val w = (size.width - SEGMENT_GAP.toPx()).coerceAtLeast(0f)
    val box = Size(w, size.height)
    val line = HAIRLINE.toPx()
    when (span.kind) {
        BarSpan.Kind.UNKNOWN, BarSpan.Kind.RUNNING -> {
            clipRect(right = w) { hatch(inks.meta) }
            outline(inks.meta, box, line)
        }
        BarSpan.Kind.PART -> when (span.numbers.single()) {
            1 -> drawRect(inks.ink, size = box)
            2 -> drawRect(inks.meta, size = box)
            THINKING -> clipRect(right = w) { ruled(inks.ink) }
            VOICE -> {
                drawRect(inks.rule, size = box)
                outline(inks.ink, box, line)
            }
            else -> outline(inks.ink, box, line)
        }
    }
}

/** A [line]-wide rule just inside [box]. */
private fun DrawScope.outline(color: Color, box: Size, line: Float) {
    val inner = Size((box.width - line).coerceAtLeast(0f), (box.height - line).coerceAtLeast(0f))
    drawRect(color, topLeft = Offset(line / 2, line / 2), size = inner, style = Stroke(line))
}

/** Thinking's pattern: lines of ink across, as on the strip beside the rows under thinking. */
private fun DrawScope.ruled(ink: Color) {
    val step = RULED_STEP.toPx()
    val stroke = RULED_STROKE.toPx()
    var y = 0f
    while (y < size.height) {
        drawRect(ink, topLeft = Offset(0f, y), size = Size(size.width, stroke))
        y += step
    }
}

/** Not measured: diagonal hatching. */
private fun DrawScope.hatch(color: Color) {
    val step = HATCH_STEP.toPx()
    val h = size.height
    var x = -h
    while (x < size.width) {
        drawLine(color, start = Offset(x, h), end = Offset(x + h, 0f), strokeWidth = HATCH_STROKE.toPx())
        x += step
    }
}

/** A part's number in a square of paper ruled in ink: how a span and its legend entry are matched. */
@Composable
internal fun NumberChip(number: Int) {
    Box(
        Modifier.size(CHIP_SIZE).background(SoftColors.ground).border(HAIRLINE, SoftColors.text)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(number.toString(), style = SumType.CHIP, color = SoftColors.text, textAlign = TextAlign.Center)
    }
}

/** One legend entry: its mark (a number, or "="), its words, its figure; one node for the screen reader. */
@Composable
internal fun LegendEntry(mark: @Composable () -> Unit, label: String, figure: String, spoken: String, sum: Boolean) {
    val weight = if (sum) FontWeight.SemiBold else FontWeight.Normal
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(CHIP_SIZE), contentAlignment = Alignment.Center) { mark() }
        Spacer(Modifier.width(MARK_GAP))
        Text(
            label,
            style = TypesetType.small.copy(fontWeight = weight),
            color = SoftColors.text,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(FIGURE_GAP))
        // A floor under the figure, so the columns hold still as a live turn's figures come in.
        Text(
            figure,
            style = SumType.LEGEND_FIGURES,
            color = SoftColors.text,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = if (sum) ANSWER_FIGURE_MIN else FIGURE_MIN),
        )
    }
}

/** The "=" before the answer's entry, where a part's number would be. */
@Composable
internal fun EqualsMark() {
    Text("=", style = TypesetType.small.copy(fontWeight = FontWeight.SemiBold), color = SoftColors.text)
}

/**
 * The rows under the bar, in the height the page leaves: the legend two to a line, the rows under
 * thinking two to a line beside thinking's strip, the line saying rows were left out when any were,
 * the path, and the earlier turns at the foot. Lines give way whole ([giveWay]); the legend's line with
 * the answer and the path never do, and nothing is placed where it would not fit.
 */
@Composable
internal fun TimingRows(
    legend: @Composable () -> Unit,
    underThinking: @Composable () -> Unit,
    path: @Composable () -> Unit,
    earlier: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strip: @Composable () -> Unit = {
        val ink = SoftColors.text
        Box(Modifier.drawBehind { ruled(ink) })
    }
    val note: @Composable () -> Unit = {
        Text(
            stringResource(R.string.turn_timing_rows_left_out),
            style = TypesetType.smallItalic,
            color = SoftColors.text2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Layout(
        contents = listOf(legend, underThinking, strip, note, path, earlier),
        modifier = modifier.fillMaxWidth().clipToBounds().testTag(ROWS_TAG),
    ) { groups, constraints -> placeRows(groups, constraints) }
}

/** A line of one or two cells, and how readily it gives way. */
private class RowLine(val cells: List<Placeable>, val xs: List<Int>, val rank: Int) {
    val height = cells.maxOf { it.height }
}

private fun MeasureScope.placeRows(groups: List<List<Measurable>>, constraints: Constraints): MeasureResult {
    val width = constraints.maxWidth
    val loose = Constraints(maxWidth = width)
    val (legendCells, underCells, stripCell) = groups
    val (noteCell, pathCell, earlierLines) = groups.drop(CELL_GROUPS)
    val legend = cellLines(legendCells, width, LEGEND_GAP.roundToPx(), LEGEND, pinned = legendCells.lastIndex)
    // A detail row's own indent sits between its pair; drawn, the two stand the column gap apart.
    val underGap = UNDER_GAP.roundToPx() - DETAIL_INDENT.roundToPx()
    val under = cellLines(underCells, width, underGap, UNDER_THINKING, pinned = null)
    val note = noteCell.single().measure(loose)
    val path = pathCell.single().measure(loose)
    val earlier = earlierLines.map { RowLine(listOf(it.measure(Constraints.fixedWidth(width))), listOf(0), EARLIER) }
    val lines = legend + under + earlier
    val gaps = LEGEND_TOP.roundToPx() + if (under.isEmpty()) 0 else UNDER_TOP.roundToPx()
    val natural = gaps + path.height + lines.sumOf { it.height }
    val height = if (constraints.hasBoundedHeight) constraints.maxHeight else natural
    val dropped = giveWay(lines.map { it.height }, lines.map { it.rank }, height - gaps - path.height, note.height)
    val kept = lines.filterIndexed { i, _ -> i !in dropped }
    val stripHeight = kept.filter { it.rank == UNDER_THINKING }.sumOf { it.height }
    val strip = stripCell.single().measure(Constraints.fixed(STRIP_WIDTH.roundToPx(), stripHeight))
    val noted = dropped.any { lines[it].rank != EARLIER }
    return layout(width, height) {
        var y = LEGEND_TOP.roundToPx()
        kept.filter { it.rank == LEGEND || it.rank == STAYS }.forEach { y = it.placeAt(this, y) }
        if (under.isNotEmpty()) y += UNDER_TOP.roundToPx()
        strip.place(0, y)
        kept.filter { it.rank == UNDER_THINKING }.forEach { y = it.placeAt(this, y) }
        // On a window too short for both, the line saying rows were left out wins over the path.
        if (noted && y + note.height <= height) {
            note.place(0, y)
            y += note.height
        }
        if (y + path.height <= height) path.place(0, y)
        var foot = height - kept.filter { it.rank == EARLIER }.sumOf { it.height }
        kept.filter { it.rank == EARLIER }.forEach { foot = it.placeAt(this, foot) }
    }
}

private fun RowLine.placeAt(scope: Placeable.PlacementScope, y: Int): Int {
    with(scope) { cells.forEachIndexed { i, cell -> cell.place(xs[i], y) } }
    return y + height
}

/** [cells] two to a line where they fit ([pairLines]); the line holding [pinned] never gives way. */
private fun cellLines(cells: List<Measurable>, width: Int, gap: Int, rank: Int, pinned: Int?): List<RowLine> {
    val pairing = pairLines(cells.map { it.maxIntrinsicWidth(Constraints.Infinity) }, width, gap)
    return pairing.lines.map { line ->
        val placed = if (line.size == 2) {
            listOf(
                cells[line[0]].measure(Constraints.fixedWidth(pairing.column)),
                cells[line[1]].measure(Constraints.fixedWidth(width - pairing.column - gap)),
            )
        } else {
            listOf(cells[line[0]].measure(Constraints.fixedWidth(width)))
        }
        val xs = if (line.size == 2) listOf(0, pairing.column + gap) else listOf(0)
        RowLine(placed, xs, if (pinned in line) STAYS else rank)
    }
}

/** How far a live figure stays behind the clock ([RUNNING_HOLD_MS]), never below zero. */
internal fun heldMs(elapsedMs: Long): Long = (elapsedMs - RUNNING_HOLD_MS).coerceAtLeast(0)

internal const val BAR_TAG = "turn-timing-bar"
internal const val ROWS_TAG = "turn-timing-rows"

/** The groups before the note, the path and the earlier turns: legend cells, cells under thinking, the strip. */
private const val CELL_GROUPS = 3

private const val THINKING = 3
private const val VOICE = 4

private val BAR_HEIGHT = 24.dp
private val SEGMENT_GAP = 2.dp
private val HAIRLINE = 1.dp
private val CHIP_SIZE = 14.dp
private val CHIP_PAD = 2.dp
private val MARK_GAP = 4.dp
private val FIGURE_GAP = 8.dp
private val FIGURE_MIN = 26.dp
private val ANSWER_FIGURE_MIN = 40.dp
private val LEGEND_GAP = 12.dp
private val LEGEND_TOP = 6.dp
private val UNDER_TOP = 2.dp

/** The gap drawn between a pair of detail rows, as the prototype's. */
private val UNDER_GAP = 10.dp

/** A detail row's start padding (`DetailRow`), which clears the strip and lies empty. */
private val DETAIL_INDENT = 14.dp
private val STRIP_WIDTH = 4.dp
private val RULED_STEP = 4.dp
private val RULED_STROKE = 2.dp
private val HATCH_STEP = 5.dp
private val HATCH_STROKE = 1.5.dp

/**
 * The two type styles, in their own object so the bar's arithmetic loads without the type scale: a
 * plain test of [barSpans] that touched [TypesetType] before the theme would meet it half built.
 */
private object SumType {
    /** The chip's numeral: 12, semibold, set in a 14 line so it centres in its square. */
    val CHIP = TypesetType.caps.copy(
        letterSpacing = 0.sp,
        lineHeight = 14.sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

    val LEGEND_FIGURES = TypesetType.small.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR)
}
