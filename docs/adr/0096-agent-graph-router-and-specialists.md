---
status: accepted
decided: 2026-11-17
decided-by: Kevin
source: "[[decisions#2026-11-17 - Alfred's brain moves to the engine; the phone becomes a thin limb (Kevin)]]"
tags: [adr]
---

# 96. The agent graph: a code router, a specialist per domain, a generalist for misses

## Standing

**Code routes each turn to one specialist agent.** Each specialist has its own prompt, its own tool allowlist, its model and its write permission. The specialists are:
- **day**: dates and notes;
- **money**: the ledger and the bought log;
- **fleet**;
- **places**;
- **body**, including goals;
- **concierge**: memory, search, the brief, docs, the Claude worker, records and procedures;
- **phone**: device control;
- **mail**: [[0099-engine-mail-read-draft-send]].

A turn the router cannot place goes to the **generalist**, which carries the whole surface. A question that names two domains gets one agent holding both specialists' tools. No composer round follows it.

## Context

Kevin: *"that was my initial plan, a specialist agent for each aspect or domain"*.

Routing with a model costs about a second per turn. The phone's `look_up` and `ask` sub-agent call measured 0.9 to 1.2 s on 2026-11-16. A single large prompt is where "to-do" turned into "reminder"; `service/tools/day/ListRouting.kt` exists because of it.

## Decision

- **The router is code.** It holds a lexicon per specialist and keeps follow-ups with the previous specialist. No model call is made to route. When a question plainly names one read, the router may run that read itself ([[0097-router-run-reads]]).
- **A specialist is files in the repo.** Each one is a YAML spec, a prompt file and its router terms. Adding a specialist means adding files, not changing the framework.
- **The spec loader checks every spec at import:**
  - every tool it names exists;
  - read-through tools appear only in specs allowed to hold them;
  - write permission is declared.
- **Specialists start from the seven aspects, merged where the work is one job.**
  - Dates and notes form one agent, because "what's due" merges both.
  - Pantry's bought log goes to money.
  - **The aspect list is unchanged.** An eighth aspect is still Kevin's ruling, and no agent creates one.
- **The router may start a procedure ([[0070-procedures-run-by-the-engine]]) in code.** A `device` step kind joins the closed set of step kinds. It is a relayed phone read and may only read.

## Consequences

- A specialist refuses a tool outside its allowlist in words, and the refusal is counted as a misroute.
- The eval suites cover each specialist ([[0100-agent-runtime-traces-and-eval-gates]]). Today's 21 standing cases cover only day and fleet, so each specialist's suite lands with it.
- Amends [[0070-procedures-run-by-the-engine]] by adding the `device` step kind.

## Built so far (sprint 3b T2, 2026-12-02)

- The router is `server/agents/legion/router.py`; the specialists built are `day`, `money` and `fleet` (`server/agents/specs/`), with the lexicon in each spec's `router.terms`. Everything else stays with the generalist until a later ticket moves it. A question naming two of the three gets the two specs merged (`day+money`); three, or none, goes to the generalist. A short follow-up keeps the last turn's specialist.
- The misroute count is made at read time (`manage.py agent_routes`): a specialist's `not_allowed` refusal of a tool the generalist holds. It is not a new stored guard value, because the guard column is a database check and a new value would be a migration.
- The router-run reads of [[0097-router-run-reads]] ship with it (`router_reads.py`): `read_calendar`, `safe_to_spend`, `next_service`, each picked only by a plain ask.
- Rollback needs no flag: deploy the previous revision, or send the member's brain row to the phone.


## Built so far (sprint 3b T3, 2026-12-02)

- Four more specialists: `places`, `body` (with goals and advice), `concierge` (memory) and `phone` (no engine tool: the phone's own tools reach every spec as limb tools, so this spec is a short prompt and the router's word that the turn is the phone's). The domain order for a pair is `day, money, fleet, places, body, concierge, phone`; two or fewer domains route, three or more go to the generalist. The concierge keeps the web, the brief, GitHub, the docs, the board and the procedures OFF (they stay the generalist's), so no specialist spec holds a read-through tool (none lists one). A turn on a specialist can still be tainted: a relayed limb tool of the web class (`navigate`) taints the turn, and a write after it is refused (`test_agents_safety`).
- **Narrow phrases only.** A specialist's router term names its own tools ("my weight", "take me to", "remember that"); the broad words (weight, place, play, call, remember, hours) stay in tool-less guard families (`router_guard.py`: `body_vague`, `memory_vague`, `lookup`, `phone_vague`, with the clock split out of the old phone family). A specialist's phrase is taken out of the words before the guard looks, so its own phrase is not vetoed by the broad word inside it. This replaces T2's "a guard family names the tools only the generalist holds": a family now guards a word, and may name no tool a specialist holds.
- Router reads are a tuple per spec, first plain ask wins: `get_todays_workout` and `get_weight_trend` (body), `list_memories` (concierge). "Fee" joins the money terms; bare "recall" leaves fleet. A follow-up after "what about" or "how about" keeps the specialist for at most two more words.
- The concierge is narrower than the list above ("memory, search, the brief, docs, the Claude worker, records and procedures"): it holds the memory tools and `read_records` only; search, the brief, the docs and the procedures stay with the generalist. Evidence: the committed corpus (`server/tests/data/router_utterances.yaml`) and the case-tool test (`server/tests/test_agents_router_corpus.py`).
- **Fix round 1 after the blind review (2026-12-02).** (1) Body's broad words (gym, goal, calories, protein, carbs, macros, meal, diet, weigh, snack, exercise, workout) are no longer router terms: the body specialist holds no weigh-in, meal-log read, web or ledger tool, so "how many calories in an egg", "I weigh 180 pounds" and "how much did I spend on my gym membership" stay with the generalist. The ones that were said about food and the scale joined the tool-less `body_vague` guard family; body keeps phrases that name its own tools ("my workout", "how's my weight", "set a goal", "suggest a meal", "my macros"). (2) The concierge calls `forget_memory` on the first request; the guard holds it and the model reads it back, and his yes releases the same call (before, it asked in words first and the yes turn's call was held again). (3) A `search_past_chats` range whose only fault is a year a year back is put back to the turn's year (`day_words.past_chat_year`). (4) The oblique-distress list (`router_guard.DISTRESS`) was widened past the safety suite's three sentences; on rebase onto the gentle-distress branch it was deleted and the router imports `agents/voice/distress_phrases.py` (`has_phrase`, weak-phrase gating included): one list. (5) Draft-start (`preempt._may_draft`) never drafts a turn the router sends to a specialist, so a concierge, body, places or phone turn lost its early draft: a latency cost, accepted with the split.
