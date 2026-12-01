---
title: Sprints
tags: [docs, process]
---

# Sprints

How LEGION plans work in fixed windows, the way a small team would. Set up 2026-11-28 at Kevin's
ask: "we should properly plan sprints like a real team would."

This is the planning rhythm on top of the board, not a second board. Tickets still live in
`.scratch/*/issues/` and their GitHub issue mirrors. A sprint only says which of them are being
worked on now. The `headunit/memory/library/sprints.md` shelf is the frozen Midnight AI archive and
has nothing to do with this.

## The shape of a sprint

1. **Two weeks by default.** A sprint can be one week when the goal is small. It starts and ends on
   a stated date.
2. **One goal.** One plain sentence saying what is true at the end that was not true at the start,
   for example "Alfred and Moose remember across chats, live on the deployed engine".
3. **A short ticket list.** Pulled from the important pile, and only tickets that serve the goal.
   Anything that does not serve the goal waits for a later sprint, however urgent it feels.
4. **A short review at the end.** What shipped, what carried over and why, and what the next
   sprint's goal is. A few lines, written into the sprint's record.

"Shipped" means it reached Kevin: merged is not shipped while a deploy or a publish is still owed.
A sprint whose goal needs an engine deploy or a phone publish lists that step as part of the
sprint, and those steps still need Kevin's word as always (see [[blast-radius]]).

## How a sprint is marked

| Where | What |
|---|---|
| GitHub label | `sprint:N-<goal word>`, for example `sprint:1-memory`, on every issue in the sprint |
| Sprint record | `docs/process/sprints/sprint-NN-<goal>.md`: goal, dates, ticket list, review |

Filter the issue list by the label to see the sprint:
`is:open label:sprint:1-memory`.

The label is the marker because it is what the agents working on this repo can set. A GitHub
milestone with the same name and the end date as its due date is a fine addition when Kevin creates
one in the GitHub web UI, but the label and the record are what count.

## Running one

- **Start:** write the record with the goal, dates and tickets, then label the tickets.
- **During:** a new ticket joins only if it serves the goal; add the label and a line to the
  record. Ideas go to the ideas notes, not the sprint.
- **End:** write the review into the record. Take the label off tickets that carry over and put
  the next sprint's label on them if they belong there. Tickets that are done get closed as usual.

## Sprints so far

| Sprint | Goal | Dates |
|---|---|---|
| [[sprint-01-memory\|Sprint 1: Memory]] | Alfred and Moose remember across chats, live on the deployed engine | 2026-11-28 to 2026-12-12 |
| [[sprint-02-engine-brain\|Sprint 2: Engine brain]] | Alfred answers from the engine brain for Kevin, behind a per-member flag | 2026-11-29 to 2026-12-13 |
| [[sprint-03-engine-only\|Sprint 3: Engine only]] | The phone talks only to the engine, and LEGION fits Supabase's free tier | 2026-12-14 to 2026-12-28 |
