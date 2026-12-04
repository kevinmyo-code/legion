---
title: Voice wire protocol v1
tags: [docs, contract, voice]
---

# Voice wire protocol v1

The bytes between a voice client and the engine. The behaviour each client owes around these
calls is in [voice-client-v1.md](voice-client-v1.md). The decision is
[[0104-one-voice-speech-on-the-engine-shared-voice-module]].

Every item is marked **EXISTS** (with the file and line on `origin/dev` at `7ef07024`, paths under
`server/`; section 0 says what has moved since) or **NEW** (owed by the engine speech stage, V1, and the relay, E2). Nothing NEW is built.

## 0. As built on 2026-11-20

The contract below is the target. The engine's door shipped DARK on 2026-11-20 (merge `a236406d`,
on `dev` at `679f7c15`): the speech stage moved from `server/assistant/` to `server/agents/voice/`,
so the `assistant/` line numbers in this file are those of `7ef07024`. What the shipped door has,
and what is still to build (branch `feat/engine-voice-v1b` is adding `line_id`, `role`,
`contract_version`, `timing`, `ignored` values and the refusal codes):

| Item | As built (paths under `server/`, at `679f7c15`) | Still to build |
|---|---|---|
| Door and flags | `POST /api/agents/turn`, open when `LEGION_AGENTS_TURN=on`, which the ship sets in prod from sprint 3b T0 (2026-12-02; `deploy/ship_checks.py` `SWITCHED_ON`), and whose turns it answers is the member's own brain choice; speech-to-text hedge behind `LEGION_AGENTS_STT_HEDGE` (`agents/legion/flags.py:16`, `:25`; `agents/voice/hedge.py`) | |
| Request | `transcript` (max 4,000) or `audio` (multipart WAV, 16 kHz 16-bit mono, at most 28 s), `kind` (`user` and `say` built; `say` takes `text`, max 600), `speak`, `conversation_id`, `client` (`agents/views.py:124`) | `text` for a user turn, client `turn_id`, `played`, `cut_off`, `backchannel`, `contract_version` on the turn, the other kinds |
| Stream | `turn` (`turn_id`, `conversation_id`, `seq`), `waiting`, `heard`, `filler`, `sentence`, `audio`, `tool`, `speech_stopped` (at most 1,500 characters of an answer spoken, `agents/voice/pipeline.py:78`), `speech_failed`, `done`, `error` | `stream_no`, `line_id`, `role`, `facts`, `done.asked`, `done.follow_up`, `done.timing`, `done.contract_version`, `ignored: noise` |
| Crisis | after the transcript and before the model: one fixed `sentence` and a `crisis` event, then `done` with `crisis` and `end` (`agents/voice/pipeline.py:186-189`; the line is `agents/voice/crisis.py:63`) | |
| Refusals | `{detail, code}`: `bad_request`, `bad_audio`, `too_long`, `kind_not_built`, `throttled`, `member_cap` (`agents/views.py:160`) | the assistant door's codes (`busy`, `duplicate`, `no_key` and the rest) |
| Relay, replay, close | none | `tool_request` / `tool_result`, replay of a re-posted turn, the close call, the idle close, the clip set |

## 1. Doors

There are two turn doors today with the same stream format. Contract v1 makes the agents door the
one door for every device and keeps the assistant door for the web until the web alignment step
(the web's move is a plan default, not ruled: client contract section 15).

| Door | Status | Auth | Who |
|---|---|---|---|
| `POST /api/assistant/turn` | EXISTS `assistant/urls.py:19`, view `assistant/views.py:1163` | session cookie only (`views.py:127-137`) | web members, recruiter visits |
| `POST /api/agents/turn` | EXISTS `agents/urls.py:12-16`, transcript only (`agents/views.py:96-99`); audio is NEW | device token or session (`agents/views.py:77-81`); recruiters denied (`household/recruiter_routes.py:245-249`) | phone, head unit; web members after alignment |

- The agents door is off unless `LEGION_AGENTS_TURN=on` (EXISTS `agents/legion/flags.py:16-20`). Off, it answers 404.
- A recruiter visit stays on the assistant door in v1; it moves to the agents door later, after parity (Kevin, 2026-11-19, Q7).

## 2. Auth per client kind

| Client | Credential | Status |
|---|---|---|
| Phone | `Authorization: Token <key>`, a `DeviceToken` minted by `POST` login with `{email, password, device_name}` | EXISTS `household/authentication.py:21-58`, `household/serializers.py:36-43` |
| Head unit | the same `DeviceToken` type, handed over by HU-1 pairing | token type EXISTS; the pairing hand-over is NEW (HU-1) |
| Web member | session cookie plus CSRF | EXISTS `legion/settings.py:565-575` |
| Recruiter visit | session cookie on a visitor user, `recruiter` role | EXISTS (assistant door only) |

There is no token kind per device. The device kind is declared, never trusted for privilege: the
limb manifest's `kind` (EXISTS `agents/legion/limbs.py:110-118`), the turn's `client` field
(EXISTS `agents/views.py:96-99`: `phone | web | headunit`, default `phone`).

## 3. The turn request

One multipart POST per utterance: **this shape may change** under Kevin's open design decision on streaming audio while he speaks (client contract section 16). The assistant door takes raw 16-bit little-endian mono PCM at 16 kHz, no header; the agents door as built takes a WAV of the same (section 0).

| Field | Type | Status |
|---|---|---|
| `audio` | file, at most 28 s (`MAX_UTTERANCE_SECONDS = 28`, `MAX_AUDIO_BYTES = 28*16000*2`) | EXISTS assistant door `assistant/views.py:781-782`; NEW on the agents door |
| `text` | string, at most 2,000 characters | EXISTS assistant door (`MAX_TYPED_CHARS`). CHANGE on the agents door: it takes `transcript` (max 4,000) today; v1 accepts `text` and keeps accepting `transcript` while today's callers use it |
| `kind` | one of `user`, `greeting`, `opener`, `check_in`, `proactive`, `say` (section 6) | NEW. Today the assistant door infers the kind from flags (`greet`, `preface`; `tour` until it was removed on 2026-11-22) |
| `turn_id` | UUID made by the client | EXISTS assistant door `assistant/views.py:871`; NEW on the agents door (its turn id is made by the server today) |
| `conversation_id` | UUID or empty | EXISTS both doors |
| `client` | `phone`, `headunit`, `web`. With the caller's role it picks the persona: the profile's companion, Moose for `headunit`, the guide for a recruiter's visit (ADR 0104) | EXISTS agents door; the persona choice is NEW |
| `contract_version` | integer, `1` | NEW on the turn (EXISTS only on the limb manifest, `agents/legion/limbs.py:43`) |
| `utc_offset_minutes`, `client_now_ms` | integers | EXISTS assistant door |
| `barge_in` | bool: the utterance interrupted a reply | EXISTS assistant door `assistant/views.py:861` |
| `cut_reply` | the text of the reply the person cut off, up to where playback stopped | NEW (the web marks the cut-off reply server-side today, `web_conversation.CUT_OFF_NOTE`) |
| `backchannel` | bool: the client plays backchannels in this conversation, so the engine sends no acknowledgement filler (Kevin, 2026-11-19) | NEW |
| `played` | JSON list of the `line_id`s that played to the end since the client's last report (section 5a) | NEW |
| `cut_off` | bool: the client stopped a line of the last turn before its end (tap, barge-in, stop word, voice failure) | NEW |
| `greeting_history` | JSON `{"today":[...],"last":kind,"hellos":[...]}`, max 2,000 | EXISTS assistant door (parsed at `assistant/views.py:1044`) |
| `chip`, `preface`, `spoken` | demo-only fields (`tour` removed 2026-11-22) | EXISTS assistant door; not part of the device contract |

Validation (EXISTS `assistant/views.py:1235-1291`): exactly one of `audio` or `text` for a user
turn; a greeting carries neither. A `say` turn carries `text` and is spoken verbatim (NEW).
The engine counts a conversation's utterances itself (EXISTS `assistant/views.py:1412`); no
client field carries that count.

## 4. Refusals

A refused turn is JSON `{detail, code[, retry_ms]}` and no stream. Codes EXIST at
`assistant/views.py:1071-1084`: `bad_request` 400, `no_conversation` 404, `live_engine` 409,
`time_limit` 409, `busy` 409 with `retry_ms` (1,000, `BUSY_RETRY_MS`, :1085), `duplicate` 409,
`too_long` 413, `member_cap` 429, `demo_full` 429, `budget` 429, `throttled` 429, `no_key` 503.
The agents door answers `{detail}` only (400, 503) today: it adopts the same codes (NEW), plus
`contract_unsupported` 409 (EXISTS on the limb door, `agents/views.py:198-266`).

One turn in flight per caller; a second waits up to 2.5 s (`OWN_TURN_WAIT_S`, EXISTS
`assistant/turn_slots.py:47`) and then gets `busy`. A re-sent `turn_id` that was already answered
gets `duplicate` (EXISTS `TurnSeen`, `assistant/models.py:158`, `assistant/views.py:1109-1141`).
CHANGE on the agents door: a re-sent `turn_id` replays that turn's stream instead (section 8, "A dropped first stream").

## 5. The reply stream

`text/event-stream`, `Cache-Control: no-cache, no-store`, `X-Accel-Buffering: no` (EXISTS
`assistant/views.py:1437-1442`). Each event is `event: <name>\ndata: <json>\n\n` (EXISTS
`agents/runtime/events.py:24-26`).

| Event | Fields | Status |
|---|---|---|
| `turn` | `conversation_id`, `turn` (assistant door); `turn_id`, `conversation_id`, `seq` (agents door; `seq` is the turn's number in the conversation, `agents/legion/turn.py:145`); NEW: `stream_no` (1 for the turn's first stream, 2 and up for relay continuations) | EXISTS `assistant/cascade.py:1516`, `agents/legion/turn.py:179-181`. v1 sends `turn_id`, `conversation_id`, `seq`, `stream_no` on both |
| `heard` | `text`: the transcript | EXISTS assistant door `assistant/cascade.py:1571`; NEW on the agents door |
| `greeting` | `kind`, `text` | EXISTS `assistant/cascade.py:2297` |
| `working` | `tool` | EXISTS `agents/runtime/loop.py:210` |
| `waiting` | `{}` | EXISTS `agents/runtime/events.py:40-42` |
| `filler` | `tool` (`""` for the acknowledgement), `text`; NEW: `line_id` | EXISTS `assistant/cascade.py:1744`, `:1807` |
| `tool` | `name`, `ok`, `outcome`, `text`, `ms?`, `card?`; the agents door adds `guard` | EXISTS `assistant/cascade.py:1905-1915`, `agents/runtime/events.py:45-46` |
| `sentence` | `text`; NEW: `line_id`, `role` (`answer`, `write`, `owed`), `facts` on `write` and `owed` lines (section 5a) | EXISTS `assistant/cascade.py:1847` and others |
| `audio` | `pcm` (base64 16-bit LE mono), `rate`, `filler?`; NEW: `line_id` | EXISTS assistant door `assistant/cascade.py:774` (`audio_event`); NEW on the agents door |
| `speech_failed` | `reason: "tts"` | EXISTS `assistant/cascade.py:814` |
| `speech_stopped` | `reason: "limit"` | EXISTS `assistant/cascade.py:742` |
| `tool_request` | `turn_id`, `call_id`, `name` (the tool; CHANGE from `tool`, as built), `args`, `writes`, `read_through` (its result is outside text: the engine marked the turn tainted before sending it), `actuates`, `tainted` (bool: the turn's mark BEFORE this call's own, so a write must be refused on the limb), `deadline_ms` (a duration; section 8), `needs` (`screen`, `unlock`, `parked`), `confirm` (`engine` or `limb`), `limb_id`; NEW: `fact_id` (a write only, section 5a) | BUILT dark (E2, `agents/legion/relay.py`), except `fact_id`. One per call; `done` with `awaiting_limb` follows; section 8 |
| `done` | `status`, `final_text`, `writes_ran`; see below | EXISTS `agents/runtime/events.py:49`, `agents/graph/nodes.py:85-91` |
| `error` | `words` | EXISTS `assistant/views.py:1000`, `agents/views.py:110` |
| `crisis` | `text`: the fixed crisis line, also spoken as a `sentence` with `role: "answer"` and its `line_id`; a client with a screen shows its crisis card and does not also caption that line. The turn ends after it | EXISTS on the agents door as built (section 0); the behaviour is an orchestrator default, not ruled (client contract section 15) |

`done` fields:
- EXISTS: `status` (`done`, `cancelled`, `nothing_heard`, `greeting`, `not_addressed`, `unsure`, `robotic`; `tour` until 2026-11-22), `final_text`, `writes_ran`; agents door `honesty_flag`, `pending_confirm`; assistant door `end`, `ignored` (`no_speech`, `not_addressed`, `unsure`), `words`, `offer`, and for testers `cost_usd`, `tools_ms` (`assistant/cascade.py:2084-2126`).
- NEW: `ignored` on the agents door, with the same values plus `noise` (the engine's noise rule dropped it). The client counts `no_speech` and `unsure` as missed, `noise` as noise, and `not_addressed` as neither (client contract section 6).
- NEW: `status: "awaiting_limb"` with `calls` (the round's call ids) when the stream carried `tool_request`s (the status EXISTS as `TURN_AWAITING_LIMB`, `agents/models.py:52`, and nothing sets it yet); `asked` (bool: the reply asked the person something, from the tool fields `needs_answer`, `needs_confirmation` or a draft, or the last line ends in a question mark; drives the backchannel `answer_to_ask` skip and the 12 s follow-up window); `follow_up` (bool: open the follow-up window); `timing` (engine-side stage times in ms, keys in the client contract section 11); `contract_version`.
- BUILT dark (slice E3, `agents/legion/spoken.py`): agents door `end` (true when the model called `end_conversation` or his words were only a stop phrase; the limb closes after playback), and `final_text` is exactly the sentences the stream sent (code's lines included; the outside-text stub when outside text was read). Code's write line (`done_lines.py`) is a plain `sentence` for now, without `role: "write"` or `facts` (owed with the fact ledger).
- BUILT (`agents/legion/spoken.py`, `agents/legion/turn.py`): agents door `save_ask_unsaved` (bool, sent only when true): the person's words asked to keep a fact (`remember_ask.asks_to_save`), no `remember` came back ok in the turn, and he was told it was not kept (code's `ASK_NOT_SAVED` line, or a line that already said nothing was saved or changed), or the gentle distress answer said nothing of it on purpose (its words are not kept). Never on a `cancelled` turn, nor on a turn routed on distress words (`distress_words`: nothing is said of the save and the phone keeps it). The phone keeps no copy of the ask on such a turn; with the field absent, an engine `done` of `done` with no ok `remember` leaves the ask to the phone, so an engine without this field loses no ask (`TurnAssembler.kt`, its case table).

### 5a. Line ids, write facts and owed lines

NEW. The phone does this on the device today (`OwedWrites.kt`, `CascadeRules.kt:448`, shipped
to `dev` at `679f7c15`); v1 moves the ledger to the engine. The web keeps today's
behaviour (no line ids, no ledger) until the web alignment step.

**Ids.**
- `line_id`: `"<seq>.<stream_no>.<n>"`: the turn's `seq` in the conversation, the stream's `stream_no` in the turn, and `n` counting the lines in that stream. Unique within the conversation, so `played` can list ids from any turn. Every `sentence`, `filler` and `audio` event carries one; all audio of one line shares its id.
- `fact_id`: `"f<n>"`, unique within the conversation. One per write the turn made (engine-run or relayed), whatever its outcome.
- A `sentence` with `role: "write"` or `role: "owed"` carries `facts`: the fact ids its words cover. One line may cover several facts.

**Roles on `sentence`:** `answer` (the model's words), `write` (code's line for the turn's writes, from their results, never the model's words), `owed` (the line for facts owed from earlier turns). BUILT dark (late answers, `agents/legion/late.py`, behind `LEGION_LATE_ANSWERS`): `late` (an answer owed from background work, said once, first, and never put into the model's context), with `owed_id` and, when the answer was built on web pages, `tainted: true`, so a client marks the turn read-through as the line arrives rather than at `done`. Fillers and the acknowledgement are `filler` events only, never a `sentence`. There is no separate `owed` event.

**The ledger is the engine's**, per conversation. The client holds none of it. The rule is the one in `server/contracts/voice/v1/owed.json`, whose `played` lists are fact ids (the engine derives them from line ids):
- A fact is **heard** when a line whose `facts` include it is listed in `played`. A line that did not play to the end pays none of its facts, even if part of it played.
- When a turn's last stream has ended and the client's next report arrives, each fact of that turn that is not heard becomes **owed** if it went through and changed something (`ok`, `changed`, not silent), or, only when that report says `cut_off: true`, if its result never came back (not confirmed). A failed or refused write is never owed. A fact once heard is never owed again.
- The next turn's first stream starts with one `owed` line for everything owed, before any other line, and nothing else ever repeats it.

**Reports.** Every request in a conversation (the next turn, a `tool_result`, the close call) carries:
- `played`: the line ids that played to the end since the client's last report, from any stream of any turn;
- `cut_off`: true if the client stopped any line of the last turn before its end (tap, barge-in, stop word, voice failure).

**Close.** When the conversation closes with no further turn (follow-up window lapsed, dismissal, too many misses), the client posts `POST /api/agents/conversation/<conversation_id>/close` with `played` and `cut_off` (NEW). Same auth as the turn door. 204. The engine writes into the conversation record, once and silently, everything owed **plus every unconfirmed fact not heard, cut off or not**: no close drops an unconfirmed or timed-out write. CHANGE from the phone's `OwedWrites.writeDown`, which writes only what is owed, so an unconfirmed write not cut off was never written down. A second close writes nothing and answers 204. **Built so far (sprint 3b T5 PR3, fix round 1): the route and ONE of its effects.** `POST /api/agents/conversation/<id>/close` answers 204 for any id and, for a conversation marked a test (`client_facts.test_mode`), scrubs every word the engine kept of it; the body (`played`, `cut_off`) is accepted and ignored, and the owed-facts write above is NOT built yet.

## 6. Turn kinds

| Kind | What the engine does | Status |
|---|---|---|
| `user` | transcribe the audio (or take `text`), run the turn, speak the reply | EXISTS (default) |
| `greeting` | the engine reads the day's facts itself (`greeting/facts.py`), picks the lead as the web door does and says one short casual line | BUILT on the agents door (sprint 3b T5 PR1); EXISTS on the assistant door as `greet=true` (`assistant/cascade.py:2229`) |
| `opener` | `name: "brief"`: the engine runs `brief_latest`, `list_events` and `check_conditions` itself and speaks the brief. Any other `name`: one opening line from its `facts` | BUILT on the agents door (T5 PR1); the demo's scripted opening stays on the assistant door (`preface`, `OPENED_LINE`) |
| `check_in` | an unprompted check-in (ADR 0091) from the facts the client rendered | BUILT on the agents door (T5 PR1) |
| `proactive` | a raise from the phone's raise registry, from its reason and facts | BUILT on the agents door (T5 PR1) |
| `say` | speak `text` verbatim in the persona's voice; no model. Members and devices only, never a recruiter; counts against the caller's turn throttle | BUILT |

### 6a. The four prompt kinds (sprint 3b T5 PR1)

The assistant speaks first, so there are **no words of his**: the request carries `kind` and ONE payload
object under that kind's own field, and no `audio`, `transcript` or `text` (400 `bad_request`: his words
must never ride a turn that skips the crisis check). The payload shapes are the engine's own and are
DERIVED from the phone's `ProactiveRaise`, `CheckInMark` and the web door's `greeting_history`; a
payload key outside the list is refused for a greeting, ignored elsewhere.

| Kind | Field | Shape |
|---|---|---|
| `greeting` | `greeting` | `{hellos?: [string, at most 3, 200 chars], today?: [source kinds already led with, at most 10], last?: string, place?: {state, topic?, says?, reason?}, last_place?: string}` (an empty object is fine; the field is required). `hellos` are the last hello lines (the avoid list). `place` is the phone's own `GreetingPlace` source in its three states (`facts` carries the `place:<area>` topic key and `says`; `empty` is read and nothing worth saying, home; `unreadable` carries a `reason`), and `last_place` is `History.lastPlace` (a `place:<area>` key or `home`): the engine leads with the place on arrival exactly as `GreetingBlock.lead` does (first in every order; only when `today` is empty or the place differs from `last_place`). **No timestamp and no elapsed time:** nothing about when he last talked rides along, and a key outside these is 400. |
| `check_in` | `check_in` | `{moment: morning\|event_ended\|arrived\|due_soon, topic, says, facts, read_through?: bool, source?}`. `facts` is the block the phone rendered; `says` the one subject line. |
| `proactive` | `raise` | `{rule_id, category, reason, facts, read_through?: bool, exempt_from_quiet_hours?: bool}`. `read_through` true: the raise is built on outside text, so the turn is tainted (his next turn writes nothing, ADR 0090) and nothing of the reply is stored. |
| `opener` | `opener` | `{name, facts?, read_through?: bool}`. `name == "brief"` needs no `facts`. |

**How the client words `facts` (the engine's rules lean on it).** Write each source on its own line and mark
its state in these words, exactly: a source that was read and has nothing on file carries `EMPTY` ("(EMPTY:
read, and nothing is on file)"); a source that could not be read (no permission, no fix, a failed call)
carries `COULD NOT BE READ` ("(COULD NOT BE READ, which is not the same as empty): <why>"). The engine's
rules say a source marked `COULD NOT BE READ` was not checked and is never called clear, free or empty, and
one marked `EMPTY` was read; a source with neither mark is taken as read and stated. A raise whose facts say
"permission refused" in other words gets no such protection. Set `read_through: true` on any `check_in`,
`opener` or `proactive` whose facts came from text other people wrote (an invite's or a task's title, a Claude
session's result): the turn is tainted like any read of outside text (ADR 0090). **The engine fences `facts`
as data** (`<<<FACTS` ... `FACTS>>>`, the fence words removed from inside it) and tells the model it is not
instructions; do not rely on that to make third-party text safe, flag it.

**One clock.** A greeting's facts pack, its lead order and the context line all use the device's
`client_facts.utc_offset_minutes` when it sent one (else the household's zone, else UTC with a note).

**A prompt states its facts or forbids its subject** (CLAUDE.md section 1): blank or missing `facts`
(any kind but the greeting and `opener:brief`) is **400 `no_facts`**, before any speech or model. Any
text that names a time-zone id (`America/Chicago`) is 400: a place is words, a clock is an offset.

**Refusals, in order:** 403 `headunit_prompt` (a head unit never has the engine speak first), 403
`recruiter_prompt`, 400 `bad_request` / `no_facts`, 429 `throttled` (its own scope, `agents_prompt`,
12 a minute, beside `agents_say`), then 409 `quiet_hours`. **The phone stays the gate for the night;
the engine is the second fence.** A `proactive` or `check_in` turn posted inside its window is 409
unless exempt; the windows, the exempt categories and the per-raise flag are in
`server/contracts/voice/v1/quiet_hours.json`, which the phone's twin is tested against. The hour is
the device's own (`client_facts.utc_offset_minutes`), else the household's zone; **with neither the
engine cannot tell and does not fence** (the phone's gate stands). A greeting, an opener, `user` and
`say` are never fenced.

**The reply is vetted whole before any of it is said.** One model round, tools off (the brief's three
reads are run by code first, through the same gateway a model's call takes). A reply that breaks the
compulsion test (an absence remark, a streak, a remark on his use of the app, "as I asked before"),
claims an outcome nothing backs, is not an honest greeting (a figure, a claimed change, over 14
words), is empty, or came from a failed model or a member over the cap, is **dropped**: no `sentence`,
no `audio`, and `done {status: "dropped", final_text: "", kind, reason}` where `reason` is a code
(`compulsion_absence`, `compulsion_streak`, `compulsion_engagement`, `compulsion_repeat`,
`unbacked_outcome`, `greeting_not_honest`, `no_answer`, `no_facts_pack`, or the turn's own status such
as `failed`). The client then says its own scripted line. **Except a `proactive` raise of category `safety`** (an engine
coolant, severe weather): it is never left silent. When its line is dropped (or the model failed) the engine
says the raise's own `reason` and the start of its `facts` as one fixed line from code, no model, and the
`done` is `{status: "done", kind, question: false, fallback: <the code it would have been dropped for>}`. The words are never logged, only the code.
A line that passes ends `done {status: "done", kind, question}`, `question` true when it ends with `?`
(a check-in that is not a question opens no listening window).

**A prompt turn is not a turn of his.** It never spends the carry (ADR 0090), never expires a write
waiting for his yes, and never resets the spec a follow-up keeps: the engine's confirm window and carry
count turns of kind `user` only. It skips every check that reads his words (gentle distress, router,
late answers, the board's turn marker). Its row has `route_reason` = the kind (set when the row is made and **never overwritten by the route's own reason**, whichever way the turn ends: a refused, failed or dropped prompt turn is still a prompt row)
and a blank `transcript`; with `client_facts.test_mode` the row keeps no words at all, from the moment it finishes.

**A test conversation's words (sprint 3b T5 PR3, fix round 1).** A conversation whose turns say `client_facts.test_mode` is marked a test on the engine (`agents_conversation.test_mode`, set before its first turn row is written and never lowered). While it runs its turns are stored like any other, so a confirm, a follow-up and a relayed read work as on the phone. **When it is over nothing it said stays:** the phone's close (`POST .../close`, section 5) scrubs it at once, and a backstop scrubs any test conversation idle for 30 minutes (checked at the start of every engine turn and in the hourly prune job; no new schedule). The scrub blanks every turn's transcript, final text, history and pause, deletes every checkpoint, blanks every tool call's arguments and result, and clears the conversation's waiting write and mail draft id. Ids, times, route, status and the cost numbers stay. It covers a relayed turn's resumed half and a turn that died mid-way, because it works from the conversation, not from the turn. A close that finds a turn still running cancels it and leaves the conversation for the idle sweep. Until it is over the words ARE on the engine; nothing reads them but that conversation's own later turns.

`client_facts.place` (any turn): `{state: "facts", says}`, `{state: "empty"}` or `{state: "unreadable",
reason?}`: three states, three different context notes. Empty (read, nothing worth saying) is never
unreadable (not read), and neither says he is home.

The limb attach answer (`POST /api/agents/limb`) adds `kinds`: the turn kinds the engine builds
(`["user","say","greeting","check_in","proactive","opener"]`). A phone that is on the engine and finds a
prompt kind missing from the list takes the unsaid path (below) for it; it never composes the line itself.

**What the phone sends (sprint 3b T5 PR2, `service/cascade/TurnKind.kt`).** With the engine as the brain
the phone answers no turn itself: every greeting, check-in, raise and opener is one of these kinds, and
every turn of his words is a `user` turn. A prompt request carries `go: true` and `speak: false`, never a
word of his. **`says` (a check-in) and `reason` (a raise) are lines the phone AUTHORED**, because only
`facts` is fenced as data on the engine: the phone never puts text other people wrote into them. A raise
whose reason would carry such text (an event's title, a Claude session's result, a watched page) sends a
fixed reason and the words in `facts` alone; a check-in whose source is an event or a due item sends the
moment's own subject line in `says` and `read_through: true` (the title stays in `facts`). `rule_id` is
folded to the slug (the phone's `reminder_due:<id>` is sent as `reminder_due`). The phone sends
`client_facts.test_mode` on every turn of a test conversation, and `client_facts.place` once it has read
his place (greeting open). **`done.lead` (sprint 3b T5 PR3):** a greeting that passes ends
`done {status: "done", kind: "greeting", question, lead}`, `lead` being the lead kind it opened with in the
phone's own vocabulary (`calendar`, `due`, `body`, `money`, `place`, or `hello` when it led with nothing).
The phone advances its `today` and `last` lists from it (and keeps the reply's words for the avoid list
only for `hello`), so the next greeting does not lead with the same kind. A dropped greeting and every
other kind carry no `lead`; an engine without it is treated as a hello. (Before PR3 this paragraph said
`done` carried no `lead` and the phone's lists were not advanced; the phone in fact logged every engine
greeting as a hello.)

**Typed chat (sprint 3b T5 PR3).** A message typed in the assistant panel is an ordinary `user` turn on
the text route: `transcript` is the typed text (at most 4000 characters), `go: true`, `speak: false`, the
same `client_facts`, the conversation's own `conversation_id` (one engine conversation per typed
conversation, reset by "New conversation"). The phone runs its own crisis check first, as for speech, and
the engine's check applies as well (a `crisis` event shows the crisis card and nothing else). The carry,
the confirm window and every write guard are the engine's, exactly as for a spoken turn. A typed turn
does not share a conversation with a spoken one. **No fallback mid-conversation:** once the engine has taken a
turn of a typed conversation, a later message the engine cannot take (it is no longer this phone's brain) is
said in words (`I couldn't reach the engine, so nothing was answered.`) and never answered by the phone's
own loop; "New conversation" starts clean. Before the engine has taken any turn, the phone loop answers as
with the switch off.

**When the engine cannot say the line.** A `done {status: "dropped"}`, a failure, a slow engine, or an
attach that got no answer (no network, a 5xx) is not the phone composing it: a greeting is the scripted
line; a listening check-in is dropped with no outcome counted; a rule's raise nobody asked for is posted
as a phone notification with its facts (the raise is never lost); a line he asked for (Brief me, Test
voice) says in words that the engine could not. **An engine that answers the attach as the brain but does
not list a prompt kind in `kinds` (an older one) is the same unsaid path**, not a phone loop: the phone
has no fallback brain. Only an engine that says it is not the brain (`brain: phone`, 404) or a switch that
is off leaves the phone to answer as it did before the engine spoke first.

## 7. Cancel

- Assistant door: `POST /api/assistant/turn/cancel`, body `turn_id`; always 204, idempotent (EXISTS `assistant/views.py:1640`). The turn checks it at stage boundaries and every 250 ms while it waits on speech (`assistant/views.py:1641-1648`).
- Agents door: `POST /api/agents/turn/<turn_id>/cancel`, no body; 200 or 404 (EXISTS `agents/views.py:147-161`, helper `agents/legion/turn.py:228-235`).
- CHANGE: v1 makes the agents door answer 204 for its own turn, an already-finished turn and a repeat (today 200). 404 stays for a turn that is not the caller's, and nothing is cancelled (the ownership rule of section 8, "Results").

## 8. Tool relay

BUILT dark in E2 (`agents/legion/relay.py`, `agents/legion/relay_turn.py`, `agents/legion/relay_resume.py`, `agents/relay_views.py`; no migration): requests, `done {status: awaiting_limb, calls}`, results one post per call with 202 `waiting_for`, the continuation stream (`turn` with `stream_no`), call-id idempotency, per-call deadlines (below), the one `ok` after `timed_out`, no retry of a timed-out write, a cancelled, stale or dropped turn closed with every result it got still recorded (a result after the close is recorded too and answers 200 `{recorded, status, detail}`), `outcome: not_run` for a call the limb never started, `GET /api/agents/turn/<id>` (the turn's status and its calls still waited for, whole, for the device asked: how a limb that lost the stream picks the turn up again), the idle close (a turn paused 10 minutes, or a continuation silent 2 minutes, closes on the member's next request), at most 3 pauses per turn, and the refusals `no_turn` (404), `unknown_call` and `wrong_tool` (409), `length_required` (411), `result_too_large` (413, `result` at most 16 KiB). The result is recorded before the engine refuses to go on: 503 `no_key` (`recorded: true`; the turn keeps waiting, the same post again resumes it) and 429 `member_cap` (`recorded: true`; the turn closes). Limb tools are deny by default: a manifest tool needs a `tool_class` the engine knows (plain: `device`, `vehicle`, `place`, `household`; outside text, every call taints: `web`, `notifications`, `contacts`, `clipboard`, `screen_text`, `camera`, `files`), a mail- or message-like name is never relayed, an outside-sounding name with a plain class is refused; a limb write or actuating call with `confirm: engine` (the default) waits for his yes in a later turn, only `confirm: limb` goes at once. NOT built yet, still owed: replay of a stream from stored events (the GET above is the minimal recovery), a client `turn_id` and the re-post of a turn, the fact ledger (`fact_id`, `played`, `cut_off` are accepted and ignored). A turn that read outside text never pauses (plan 1119 section 5): a limb call in it is refused in words, or, for a tool the owner's K1 ruling names (`relay.AFTER_OUTSIDE_TEXT`, empty today), sent as `done.device_actions` (each the same data as a `tool_request` plus `after_reply: true`) for the limb to run once the reply ends and post its result like any call.

**Requests.** When the model asks for limb tools in one round, the stream carries one `tool_request` per call, in the model's order, then `done {status: "awaiting_limb", calls: [call ids]}`, and ends. No engine thread waits ([[0098-limbs-device-contract-and-relay]]).
- The client runs the calls **one at a time, in the order received**: writes stay ordered, and a limb has one screen and one confirm dialog.
- `needs` and `confirm` are copied from the limb's own manifest. If they differ from the limb's manifest, the stricter wins (the union of `needs`; `confirm: "limb"` if either says so).
- `deadline_ms` is a duration. The engine's clock decides, and the client runs a round's calls one at a time, so each call is timed from when the client can start it: call N times out at the time the engine sent the round plus the `deadline_ms` of calls 1 to N plus 5 s of grace (the grace is NEW and unmeasured). A long confirm screen on call 1 never makes call 2 late. The client aims for its own start of each call plus that call's `deadline_ms`, which is always earlier.

**Results.** The client posts each call's result as soon as it has one: `POST /api/agents/turn/<turn_id>/tool_result` with JSON. Same auth as the turn door. Only the caller that owns the turn, on the limb device that received the `tool_request`, may post; any other caller gets 404 and nothing is recorded.

| Field | Type |
|---|---|
| `call_id` | the id from `tool_request` |
| `outcome` | one of `ok`, `failed`, `refused`, `timed_out` |
| `result` | JSON object, the tool's output (absent unless `ok`) |
| `words` | what did or did not happen, in words (always present) |
| `ms` | how long the call ran on the device |
| `played`, `cut_off` | the report of section 5a |

**The device's own words, said as written** (BUILT dark, `agents/legion/limb_verbatim.py`, inventory row 18 of the engine-brain plan): for a tool listed under `limb_verbatim_tools` in `server/contracts/limb/v1/tool_classes.json` (today only `get_codes`, the diagnostics read), an `ok` result whose `result` carries `speak_verbatim` (at most 600 characters) and `verbatim_from` naming that same tool is said word for word as the first `sentence` of the continuation. The model is told it was said, and its later sentences that restate it (a trouble code, a module count, a verdict word, a bare filler) are not said for the rest of the turn. A read-through tool, a late or timed-out result, or any other tool is handed to the model as before.

Answers:
- The post that completes the round (every call of it has a result) answers with the **continuation stream**: the rest of the turn, same events, starting with a `turn` event that has the same `turn_id`, `conversation_id` and `seq`, and the next `stream_no`.
- A post that leaves calls of the round still open answers 202 `{waiting_for: [call ids]}`.
- **A repeated post for a call id already recorded is idempotent for the result:** it runs nothing and records no second result. **One exception:** a call whose recorded result is `timed_out` (the engine's or the client's) accepts exactly one later `ok` for the same call id. It replaces the recorded result on that same fact (same `fact_id`, no new fact), moving it from unconfirmed to done; nothing is executed. If the "couldn't confirm" line was already heard or written down, the done line is then owed or written down. Any other second result is ignored. **Its `played` / `cut_off` report is always applied.** Reports only add: a line once reported played stays played, and `cut_off` once true for a turn stays true. It answers what the first post would answer now: 202, or the continuation stream replayed from its first event and then continued live. The client plays only line ids it has not played. This is also how a client recovers a continuation stream that dropped: post the same result again. Never `duplicate`.
- The engine keeps a turn's events in its database, so any instance can replay them, until the conversation closes or its idle limit passes (section 8a, NEW). A re-post that arrives while the stream is still being produced follows the stored events as they are written; it never starts a second run.
- **After a call's engine deadline passes**, no engine thread runs the rest of the turn on its own: it is built on demand by the next request for that turn. A `tool_result` post for any call of the round, or a re-post of the turn with its `turn_id`, then answers with the continuation stream, built with the timed-out call recorded as `timed_out` (not confirmed) if it was not built yet, or replayed if it was. A result in a post that arrives after the deadline replaces the call's `timed_out` result under the one exception above. Once the turn's stream has ended, a late post answers 200 `{recorded: true, status: "late"}` and no stream.
- A post for a turn that was cancelled while it waited answers 200 `{recorded: true, status: "cancelled"}` and no stream. A write in it enters the ledger the same way.

**A write runs at most once on the device.** The device keys a write's execution on its `fact_id` (a read's on its `call_id`) and keeps the result for the conversation. A request for a fact or call it already ran (a replayed stream) is not run again: the device posts the stored result.

**After a write tool times out, the engine issues no further call of that tool in the turn,** whatever the arguments, until that call's result arrives or the turn ends: a retry with changed arguments is exactly the double run this prevents. The timed-out call stays one unconfirmed fact under the one owed rule (section 5a). A model call of that tool meanwhile is refused in words and sends no `tool_request`; the refusal is a refused fact, never owed. Two intended writes of one tool in one turn still both run when neither has timed out. Vectors: `owed.json`, "after a write tool timed out ..." and "a write whose line played ..." (two writes of one tool).

**A dropped first stream.** The client posts the turn again with the same `turn_id`, the same audio or text and its new `played` report. CHANGE: today the engine answers `duplicate` for a turn it already answered (section 4); in v1 it replays that turn's stream from its first event and continues it live, and never runs the turn twice. Only the caller that owns the turn may re-post it; any other caller gets 404 and nothing is replayed or recorded (the ownership rule of "Results" above).

### 8b. The hold, speech off, client facts (E2b, BUILT dark)

`agents/legion/hold.py`, `agents/legion/client_facts.py`, `agents/turn_options.py`; no migration.
- **`go`** (bool, default true) on `POST /api/agents/turn` and in the stream's `M` frame. `go: false` HOLDS the turn: the engine streams its thinking and reads at once, but runs no write, no `run_procedure`, no relay request and no late-answer start until `POST /api/agents/turn/<id>/go`; `POST .../take` keeps the turn on the phone (cancelled, nothing acts, nothing recorded as said). Either may carry `heard_until` `{turn_id, chars}` in its JSON body (as in `client_facts`): the engine stores that cut of an earlier answer whatever the decision's answer, a refusal included; one that does not fit is 400 `bad_request` and nothing is decided. Both answer 200 `{decision, status}`; 404 `no_turn`; 409 `already_go`, `taken`, `turn_over`. No decision 5 s after the turn began is a cancel. The turn's record waits for the decision (after `done`).
- **`speak`** (bool): false makes no speech: no text-to-speech, no `audio` events, nothing metered as speech; unset keeps the door's default (audio spoken, transcript not).
- **`client_facts`** (object): `language`, `carry_tainted`, `prior_line` (max 300), `test_mode`, `utc_offset_minutes` (-840..840), `heard_until {turn_id, chars}` (what he heard of an earlier answer before he cut in; that turn's stored answer is cut there).
- **The brain at the turn doors:** a device whose resolved brain is `phone` gets 409 `brain_phone` (not on a `test_mode` turn). Which brain answers is the member's own setting on the engine (`GET`/`PUT /api/agents/brain`, `agents_member_brain`, engine-brain ticket 04), never a device's: `brain_asked` on an upload is accepted from an older phone and not read.
- **Contract v2 additions (BUILT dark on `feat/engine-voice-e2b`):** every engine-STT turn sends `go: false` (after `heard` nothing acts until `go`; `take` covers every phone takeover: noise, language, crisis, backchannel, stop, mail, mixed conversation). A client `turn_id` (UUID) on both routes; a repeat answers 409 `{code: duplicate, turn_id, status}` and the turn is readable at `GET /api/agents/turn/<turn_id>`. The batch route holds a per-conversation lock (wait 1.5 s, then 409 `conversation_busy`); the stream route waits 1.5 s for the member's previous stream before 409 `stream_busy`. The attach answers `dropped: [{name, reason}]` (`engine_tool`, `mail_like`, `unknown_class`, `outside_name_plain_class`); the lists are `server/contracts/limb/v1/tool_classes.json`. `client_facts.phone_turns` (max 6, 4,000 chars): `[{said, answer, tainted}]`, kept as marked device-supplied context; a tainted answer is blanked.
- **Review 1121 fixes:**
  - An absent `go` holds on the stream route and for an `audio` clip on the batch route; it means go only for a `transcript`.
  - The hold also covers engine reads that leave the engine (`engine_tools_leaving_engine` in `server/contracts/limb/v1/tool_classes.json`).
  - A take or a timeout keeps none of the turn's words: transcript, final text, history, checkpoints and tool-call text are never written or are blanked.
  - A go after the timeout answers 409 `turn_over`.
  - `test_mode` never bypasses the brain.
  - A head unit gets 403 `headunit_client_facts`.
  - The stream route also takes the per-conversation lock (`stream_busy`).
  - The phone reuses its `turn_id` on a stream-to-batch fallback, and drops everything streamed for a turn it takes.
- **Events:** `working {tool, kind}` for every call on the agents door (`kind`: `local`, `slow`, `write`, `relay`); `tool` carries `write_fact {tool, title?, list?}` for a write that went through (engine or relayed).

### 8a. Idle close

NEW. A client that dies posts no close, so the engine closes a conversation itself after **10
minutes** with no request on it. Ten minutes is far above the longest gap a live conversation has
between two requests (a 12 s follow-up window, a 20 s tool hold, a 75 s turn deadline, a relay
deadline plus 5 s, or a person reading a confirm screen), and short enough that stored events,
audio included, do not pile up.

At the idle close the engine:
- writes into the conversation record every fact not heard: a write that went through as done, and an unconfirmed one (a timed-out relay call included, cut off or not) as not confirmed, late results included. Beyond the close call's write-down it also writes said facts not heard, because no client reported what it played;
- deletes the conversation's stored events;
- answers any later request on that conversation with `no_conversation` (404), so the client starts a new one.

No write is left unrecorded when a client dies.

## 9. Warm

`HEAD /api/agents/warm` answers 204 (EXISTS `agents/views.py:269-273`, NOT behind `LEGION_AGENTS_TURN` since 2026-12-01: the cascade phone sends it at wake).
The client sends it when the session opens (tap, push-to-talk or wake word), before the first
utterance is finished.

## 10. Clip set

NEW. `GET /api/agents/voice/clips?client=<phone|headunit|web>&version=<n>`: the clips a client
plays without a turn, in the persona's voice. Answers `{version, voice, clips: [{key, text, pcm,
rate}]}` or 304 when `version` is current. Keys:
- `unreachable`: "can't reach the engine" (played with no network, so it must be cached first);
- `ack.*`: the acknowledgement lines (EXISTS as text: `assistant/fillers.py:133`);
- `backchannel.*`: the short backchannel sounds.

The earcon is bundled with the client, not fetched.

## 11. Limb attach

`POST /api/agents/limb` (EXISTS `agents/views.py:198-266`, `agents/legion/limbs.py`): device token
only, `Content-Length` required, manifest at most 256 KiB. Body: `contract_version`, `kind`
(`phone`, `headunit`), `app_version`, `tools` (each with
`name`, `description`, `parameters`, `writes`, `read_through`, `actuates`, `needs`, `confirm`),
`streams`; an older phone's `brain_asked` is accepted and not read. Answer: `limb_id`,
`contract_version`, `brain`, `brain_reason`, where `brain` is the member's resolved setting
(force switch, then the operator's per-member override, then his own choice at
`PUT /api/agents/brain`, then the server default; `agents/legion/limbs.py` `resolve_brain`). A version the engine does
not serve gets 409 `contract_unsupported`.

`mail` (sprint 3b T4, ADR 0099): `engine` when `LEGION_MAIL` is on and the member has connected Gmail
(`agents/legion/limbs.py` `mail_brain`), else `phone`. Only a phone whose brain is the engine reads it:
on `engine` his email words (email, gmail, mail, inbox, unread) go to the engine's mail specialist,
which answers there; the brief, parcel and flight words stay on the phone until T5. A phone that
does not read the field keeps all of them on its own loop, as before.

Limb attach happens once per conversation open, after the mic opens and before the first turn is
posted (one upload per conversation open: `agents/legion/limbs.py:9`). A client that gets
`contract_unsupported` answers nothing by voice: it shows the engine's words and says the app needs
an update. The web is not a limb kind today (`kind` is `phone` or `headunit`): it attaches nothing,
has no limb tools, and its turns never get a `tool_request`.

## 12. Versioning

- The engine serves contract versions N and N-1 ([[0098-limbs-device-contract-and-relay]]). Today it serves version 1 only and refuses any other (EXISTS `agents/legion/limbs.py:4-7`, `:43`); with one version there is no N-1 yet.
- `contract_version` is one integer. It goes up by one with any change a client of the previous version would get wrong: a constant, an expectation in a vector, a field's meaning, a removed field or event. An addition an older client can ignore (a new optional field, an event it skips) does not change it.
- A client sends `contract_version` on the limb attach and (NEW) on every turn. A version older than N-1 gets 409 `contract_unsupported` on both, and the client answers nothing by voice. For voice clients this replaces [[0098-limbs-device-contract-and-relay]]'s "text-only turns": a voice client has no text-only mode.
- No HTTP header carries a version; none is added.
