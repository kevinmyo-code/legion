---
status: accepted
decided: 2026-11-17
amended: 2026-12-03
decided-by: Kevin
source: "[[decisions#2026-11-17 - Alfred's brain moves to the engine; the phone becomes a thin limb (Kevin)]]"
tags: [adr]
---

# 97. Router-run reads: code may run the read a question plainly asks for

## Standing

**AMENDED 2026-12-03 (Kevin):** more reads, a day follow-up's read, and two reads whose answer code says with no model round, behind `LEGION_AGENTS_WIDE_READS`. See the amendment below; the limits are unchanged.

**Some questions plainly ask for one read: what is due today, a balance, the cars on file. When the router recognises one, code runs that read before the model's first round.**
- The read goes into that turn's history as a real tool call and its result, so the model answers in one round instead of two.
- **Reads only.** The router never runs a write. Every write still goes through its tool, its guards and its confirm gate.

## Context

A data question today costs two model rounds around one tool. Measured on 2026-11-16, the first round takes about 1.0 s.

The agenda block ([[0093-voice-agenda-block-is-a-bounded-push-exception]]) won that second back for one domain by pushing context into every turn. This ruling generalises the gain without the push: the question pulls the read.

## Decision

- The read is the same engine tool the model would have called. It runs as the member, under `visible()`, and the trace marks it router-run.
- A read that returns third-party text taints the turn exactly as the model's own call would ([[0090-no-write-after-third-party-text]]).
- **Router-run reads replace the pushed agenda block** once the engine brain answers turns. The block retires with the phone loop ([[0095-alfreds-brain-runs-on-the-engine]]).
- For CLAUDE.md section 7's "pull-based tools always", a router-run read counts as pulled.

## Consequences

- A misrouted read costs one wasted query and no model round. The model can still call any tool in its allowlist.
- Amends [[0093-voice-agenda-block-is-a-bounded-push-exception]].

## Amendment 2026-12-03: wider reads, and answers code says (Kevin)

Kevin: *"skip the second round more often: widen router-run reads (ADR 0097) and code-spoken ends_turn tools."*

**Standing.** Behind `LEGION_AGENTS_WIDE_READS` (off unless `on`; off, the router picks exactly the reads it did before):

- **More reads the router runs**, each only when the words are the question and nothing else (`server/agents/legion/router_reads.py`, `WIDE_READS`). The model then answers in one round:
  - day: `read_list` (reminders, the to-do list); `read_calendar` for this week or a named weekday;
  - money: `monthly_spend`, `budgets`, `list_pending_transactions`, `net_worth`, `runway`, `cash_flow`;
  - body: `list_goals`;
  - concierge: `list_memories` for "what's in my memory".
- **A day follow-up's read.** "and tomorrow?", "what about Friday" re-runs `read_calendar` for that day, only when the last turn was the day specialist's and its one read was the calendar.
- **Two answers code says, with no model round** (`server/agents/legion/read_words.py`):
  - `read_calendar` for a "what's due" ask: what is overdue, what is due in the window, how many are done;
  - `read_list`: the open reminders, then the to-do list.

  Code speaks only when the whole utterance is that ask ("what's due today and how are my grades" is read, not said), the read is the turn's one read, and the words can be made whole. Otherwise the model answers from the read in one round. "This week" is today and the six days after it.
- **One today.** The router builds the window from the turn's day: the device's, when it sends its UTC offset. The read counts overdue rows and words "today" on the household's zone, UTC when it has none. Code speaks only when the read's own today is the turn's day, and every "today", "tomorrow" or "yesterday" a row carries means that day. Otherwise the model answers. "Nothing is overdue." is said only when the read itself says it, which it does only once it has looked.
- **An ask that names school is the model's.** Code's due answer lists everything due, reminders included. "What's due for school", homework and assignments are read, and the model answers.
- **`get_energy_estimate` is not a router read.** It is labelled a read, but its GET can store a proposal. The model still calls it as before.

**Limits, unchanged and checked at load** (`check_router_reads` covers the wide table):

- **Reads only**, never a write.
- **Never a read-through tool**: no mail, web or GitHub text ([[0090-no-write-after-third-party-text]], [[0099-engine-mail-read-draft-send]]).
- **Never a read that leaves the engine**, and never a tool code already speaks verbatim.
- **Never for a recruiter.** The route refuses a recruiter before any read runs ([[0068-recruiter-role-narrows-only]] stays default deny).

**Honesty** (CLAUDE.md section 1, [[0031-speech-honesty-clause]]):

- Code's words state only what the read returned, in words.
- Empty is said as empty ("Nothing open is due tomorrow.").
- A read that failed or was refused, a result that says it could not see a source, a shape the words do not know, or more than eight items goes back to the model. Unknown is never said as empty.

**Decided by the builder, not Kevin (pending the orchestrator's acceptance):**

- Code-said answers come only from a router read, never from the model's own call. The model also calls `read_list` and `read_calendar` before a write (to find the line to tick), and a turn that ended on the read would drop that write.
- No tool result gains `speak_verbatim` or `ends_turn`, so the web door and `/mcp` are unchanged.
