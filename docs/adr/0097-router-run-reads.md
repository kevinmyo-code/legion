---
status: accepted
decided: 2026-11-17
amended: 2026-12-05
decided-by: Kevin
source: "[[decisions#2026-11-17 - Alfred's brain moves to the engine; the phone becomes a thin limb (Kevin)]]"
tags: [adr]
---

# 97. Router-run reads: code may run the read a question plainly asks for

## Standing

**FIXED 2026-12-05 (a bug fix: Kevin ruled the engine's misroutes fixed; how they are fixed is the builder's, not a new ruling):** the engine's table read the answer to another question (another day, a past tense, a money or car question in day words, someone else's calendar, a to-do list read as the calendar). It now reads only when an ask is wholly one known question plus at most one day code resolves. Every change takes reads away but one: any whitespace between words (two spaces, a tab, a line break) is made one space, so such a sentence reads what the table before the fix read for the same words single-spaced. No other sentence of a generated grammar reads, or has code say its answer, where that table did not; most of the grammar is spelled from the table's own patterns, so a form, a day, an opener or a joint added to them is tested the day it lands, and `server/tests/test_router_reads_no_widening.py` fails if one does. The limits are unchanged. See the 2026-12-05 fix below.

**AMENDED 2026-12-05 (Kevin):** on the phone, a money question's router read may be the money helper, the daily brief may be a router read and marks the turn read-through, and a router read whose result carries `speak_verbatim` is spoken as after the model's own call. Cars, body and free-text searches are not phone router reads. See the 2026-12-05 amendment below.

**AMENDED 2026-12-04 (Kevin):** router-run reads extend from the engine to the phone's own loop, which stays the brain on the phone ([[0105-on-the-phone-the-brain-and-speech-stay-on-the-phone]]). Same limits. See the 2026-12-04 amendment below.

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
- **Never a read that leaves the engine**, and never a tool code already speaks verbatim. This binds the engine's table; on the phone, see the 2026-12-05 amendment.
- **Never for a recruiter.** The route refuses a recruiter before any read runs ([[0068-recruiter-role-narrows-only]] stays default deny).

**Honesty** (CLAUDE.md section 1, [[0031-speech-honesty-clause]]):

- Code's words state only what the read returned, in words.
- Empty is said as empty ("Nothing open is due tomorrow.").
- A read that failed or was refused, a result that says it could not see a source, a shape the words do not know, or more than eight items goes back to the model. Unknown is never said as empty.

**Decided by the builder, not Kevin (pending the orchestrator's acceptance):**

- Code-said answers come only from a router read, never from the model's own call. The model also calls `read_list` and `read_calendar` before a write (to find the line to tick), and a turn that ended on the read would drop that write.
- No tool result gains `speak_verbatim` or `ends_turn`, so the web door and `/mcp` are unchanged.

## Amendment 2026-12-04: the phone's loop runs router reads too (Kevin)

Kevin, on plan Q1 (router-run reads, code-said answers and the day follow-up on the phone loop): *"yeah not everything needs tools and be that strict. go with ur pick."*

**Standing.** The phone's own voice loop may run the one read a question plainly asks for before the model's first round:
- **Recorded as a tool call of that turn**, with its result, exactly as on the engine. For CLAUDE.md section 7's "pull-based tools always", it counts as pulled.
- **Reads only.** Never a write. Every write still goes through its tool, its guards and its confirm gate.
- **The allow shape.** A read runs only when the whole sentence is one known question, plus at most one day the code resolves itself. Any other word left over means no read, and the model answers as before.
- **Never third-party text.** No mail, web or news read runs this way ([[0090-no-write-after-third-party-text]]), except the daily brief, which marks the turn read-through (2026-12-05 amendment).
- **The 2026-12-03 amendment's day follow-up and answers code says** extend to the phone too, under the same honesty rules. So do the two plan picks the engine table lacks: the grocery list read and the time said by code.
- **The full set comes after the first version lands.** Kevin: *"i waht the full set added once first version lands"*. Then the phone's reads extend to money, cars, body, shopping, memory, the brief, other named lists and follow-ups. Of these, cars and body wait until each has a read-only path, and shopping and memory mean the grocery list and the list of all memories, never a search by item or subject (2026-12-05 amendment). The limits stay: never mail, web or news, the brief excepted; never a write; not a vague ask; never the ID vault ([[0076-the-id-vault]]).
- **The agenda block** ([[0093-voice-agenda-block-is-a-bounded-push-exception]]) does not retire with the phone loop, which stays. By plan pick Q1(c) it stays until router reads on the phone cover today's asks, then retires.

**Two tables.** The rule lives twice: in Kotlin on the phone and in Python on the engine. The shared fixture `shared/router-reads/phrasings.txt` is read by tests on both sides; what it does not pin, and the engine's wrong reads (fixed 2026-12-05), are in [[0105-on-the-phone-the-brain-and-speech-stay-on-the-phone]]'s Consequences.

## Amendment 2026-12-05: the phone's full set, three points settled (Kevin)

Asked three numbered points on the phone's full set of router reads, Kevin: *"yes to all 3"*.

**Standing.**

- **The money helper may be a money question's read.** On the phone, a money question's router read may be `look_up` `ask_money`, intent ask, with his own words unchanged. It is the one helper allowed, and its own model request still runs. Never the car helper (its VIN lookup can refresh a stored row) or the body helper (its energy estimate can store a proposal).
- **The daily brief is the one third-party read.** On the phone, no mail, web or news read runs as a router read, except the daily brief (`day get_sitrep`). It marks the turn read-through exactly as the model's own call of it does, so [[0090-no-write-after-third-party-text]]'s refusal and one-turn carry apply. The engine's table is unchanged: it runs no read-through tool.
- **A verbatim result is spoken.** On the phone, a router read whose result carries `speak_verbatim` (balance and budget views) is spoken by the phone as it is after the model's own call. The 2026-12-03 limit "never a tool code already speaks verbatim" binds the engine's table only.

**The orchestrator's reading of the standing limits, not a new ruling:**

- **Cars and body are not phone router reads** until each has a read-only path. This narrows the 2026-12-04 full set.
- **A free-text search is not a phone router read**: last bought by item, memory recall by subject. Code cannot know what the model would have searched for.
- **A read whose argument is checked against stored data is allowed**, such as a list by its name, as stored.
- **A read that fails is never seeded; an empty one is handed over as it came.** After a failed read the model answers as before.
- **The full set as it lands:** the calendar and the day, named lists, groceries, to-dos, reminders, the brief, the list of all memories, budget names, and money through the helper.

## Fix 2026-12-05: the engine's table reads only the question asked (bug fix)

Kevin ruled the engine's misroutes fixed. ADR 0105 had recorded them as an open defect. **Ruled:** fix them. **Recorded by the builder, not ruled:** how, below, taken from the shape six review rounds gave the phone's table. Every change narrows: a sentence reads what the table before the fix read for it, or less, or nothing. The one difference kept is spacing: any whitespace between words (a run of spaces, a tab, a line break) is made one space. So "what's on my calendar today" with two spaces between every pair of words, or "when is my next service" with two before "service", reads what the same words with single spaces read; the table before the fix read nothing for those two. Keeping the runs instead would have lost reads that table made when one gap held two spaces ("what's on my calendar today" with two before "on", which it read as today). The limits above are unchanged.

- **The allow shape, as on the phone.** A read runs only when an ask is wholly one known question, followed by nothing or by one day code resolves: today or a part of it, tonight, tomorrow or a part of it, this week, or a weekday that is not today's. A greeting, a filler word, a name and a comma, "tell me" or "show me" may open it and "please" or "thanks" close it, where the table before the fix read with them. A word a refusal keys on is never taken for a name: an act ("Cancel, what's on my calendar today"), a day or a span ("Friday,", "Before,"), or someone else's ("Mia's,"); the sentence reads nothing. Any other word left over means no read, and the model answers as before (`server/agents/legion/router_reads.py`).
- **His clock** (the device's offset, else the household's zone, as the turn's day already is). Before five, "tonight" and "tomorrow" read nothing: they may mean the day already begun.
- **Two asks.** "What do I have today and can I afford lunch" still reads both. Two asks joined by "and", ", and" or a comma read only when each is wholly a question of a different spec, or one is a question of its own left to the model that asks no read spec's subject again and reaches for no one else's ("what's due today and how are my grades" is read; "... and when do I see the dentist", "... and what does another member have" or "... and what's on hers" is not). A day said in the other ask must be the day read, and a span in it ("until", "by", "weeks") beside a day only the wide table's window reads (a week, a weekday, or a day other than a bare today or tomorrow after a homework or assignment ask) refuses the sentence, as that window did. A read of today's figure (the spendable figure, today's workout or weight) beside a day ask that reads another day is dropped, and the day's read runs alone (the table before the fix read both).
- **A car** in a service ask is said as a car (car, truck, vehicle, SUV). The router cannot see which cars the household has without a database read, so a car's own name ("the Ranger") reads nothing and the model looks it up, as does anything else with a service ("the Roomba", "the dishwasher"). The fleet eval case that read "is the Ranger due for service?" is out of its cassette until a live re-record.
- **Money.** A month, a season, a holiday or a date as the thing he may afford ("a trip in June", "this summer", "Christmas", "lunch on the 5th", "lunch on dec 5") reads nothing: the read is today's figure. So does a thing he takes back ("a coffee never mind", "a coffee not"); "or not" changes nothing and still reads.
- **School work.** With wide reads off, a homework or assignment due ask reads only with a bare "today" or "tomorrow" after it, as before the fix; with them on, also with any other day the table takes, when the ask stands alone or first of two and no greeting, name or "tell me" opens it. "What homework is overdue" reads today with nothing after it, wide reads off or on, and reads nothing with a day after it.
- **No read ahead of a write** now also covers swap, skip, start, finish, clear, push, share, send, tell (but for an opening "tell me"), text and email, anywhere in the sentence: "Swap, what's on my calendar today" reads nothing.
- **The day follow-up** reads only after a turn whose one read was the calendar, as on the phone.
- **No free-text search** (last bought by item, recall by subject) was ever an engine router read; none is added.
- **Checked, not hoped:** `server/tests/test_router_reads_no_widening.py` runs a generated grammar (`server/tests/router_reads_grammar.py`) through `router.decide`, wide reads off and on. Its hand-written rows hold every day form times every day phrase, the other asks alone and with a day, two asks both ways round, openers and closers and both at once, every refused word where a name and a comma go, writes beside a read, someone else, runs of space, follow-ups, the small hours, and the classes review found. Its spelled rows are read off the table's own patterns: every string each rule's forms take (every "what's", "what is" and "whats" with every determiner), crossed with the days, openers, closers, end marks and joints the table takes, and every word a refusal keys on, the table's and the one's before the fix, in each slot that takes free words (a name, an ask left to the model, a thing he may afford, a follow-up). The test fails on any read the table before the fix (b5822c153) did not make for the same words, or for a row with odd whitespace, the same words single-spaced, and on any answer code says that that table's code did not say. That table's picks are a committed snapshot, `server/tests/data/router_reads_base_picks.txt`; `python tools/router_reads_base_snapshot.py` rewrites it when the grammar or a pattern changes, and the test fails when the snapshot's header names any other commit, or a grammar fingerprint other than this grammar's (it checks the header line, not that the picks were made at that commit). What the spelled rows do not hold is listed in the grammar's own docstring.
- **Known limit, unchanged:** the day follow-up does not look at which day the last read held, so "and tomorrow?" reads tomorrow even when that read already covered it.
- The sentences: `server/tests/data/router_reads_misroutes.txt`, wide reads on and off. The shared fixture's `engine=` rows mark where the engine still differs from the phone: where the phone reads and the engine does not (`engine=none`), and where the engine reads and the phone does not (a greeting, "please", "the calendar", "this Friday").
