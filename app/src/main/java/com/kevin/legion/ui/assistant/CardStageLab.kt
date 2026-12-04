package com.kevin.legion.ui.assistant

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevin.legion.assistant.cards.ConversationCard
import com.kevin.legion.board.LabWords
import com.kevin.legion.ui.theme.soft.SoftColors
import com.kevin.legion.ui.theme.soft.TypesetType

/**
 * The Lab card's body (LAB-517 T2): per project its name and the board's counts, then each thing
 * waiting on him under it; where work runs, a line per machine, then its waiting sessions and the
 * Claude tasks waiting for his yes under it (the "No machine" place has only those, and the tasks
 * waiting for him to pick a machine); GitHub, a line per repo or the engine's words for why it is
 * not known. Every word is the engine's or
 * [LabWords]; a board the laptop never sent says so in the card's note (drawn by [CardPage]) and
 * never as "nothing open".
 */
@Composable
internal fun LabBody(card: ConversationCard.Lab) {
    val view = card.view
    if (view.boardSent && view.projects.isEmpty()) RuledLine(LabWords.NOTHING_OPEN)
    view.projects.forEach { p ->
        LabRow(p.name, LabWords.counts(p), strong = true)
        p.needs.forEach { LabRow(it.title, LabWords.need(it), indent = true) }
        MoreLine(p.more)
    }
    LabHead("Where work runs")
    if (view.places.isEmpty()) RuledLine(LabWords.NO_MACHINE)
    view.places.forEach { p ->
        LabRow(p.name, LabWords.place(p), strong = true)
        p.needs.forEach { LabRow(it.title, LabWords.need(it), indent = true) }
        MoreLine(p.more)
    }
    LabHead("GitHub")
    if (!view.github.configured) view.github.note?.let { RuledLine(it) }
    view.github.repos.forEach { LabRow(it.repo.substringAfter('/'), LabWords.repo(it), strong = true) }
    MoreLine(view.github.more)
}

@Composable
private fun LabHead(text: String) {
    Text(
        text.uppercase(),
        style = TypesetType.caps,
        color = SoftColors.text2,
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
    )
}

/** A ruled row: a title (two lines at most, an agent may have written it) and its words under it. */
@Composable
private fun LabRow(title: String, words: String, strong: Boolean = false, indent: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(start = if (indent) INDENT else 0.dp, top = 8.dp, bottom = 8.dp)) {
        Text(
            title,
            style = if (strong) TypesetType.bodyStrong else TypesetType.body,
            color = SoftColors.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(words, style = TypesetType.small, color = SoftColors.text2)
    }
    HorizontalDivider(thickness = 1.dp, color = SoftColors.barRule)
}

private val INDENT = 16.dp
