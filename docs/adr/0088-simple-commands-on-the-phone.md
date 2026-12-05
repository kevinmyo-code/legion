---
status: accepted
decided: 2026-11-10
amended: 2026-12-05
decided-by: Kevin
supersedes: []
source: "[[decisions#2026-11-10 - Simple commands on the phone's own recogniser (Kevin)]]"
tags: [adr]
---

# 88. Simple commands are done on the phone; everything else goes to Alfred unchanged

## Standing

**AMENDED 2026-12-05: the phone's cascade does it too.** The cascade is the phone's voice
([[0092-phone-voice-is-a-cascade-live-retired]], [[0105-on-the-phone-the-brain-and-speech-stay-on-the-phone]]),
and until now the switch reached only the Live path. Kevin ruled only that it be wired into the
cascade: *"yes wire it. anything that makes it faster"*. **Everything else in this amendment is the
orchestrator's reading, not a ruling**, after a blind review found three wrong-action paths in the
first build; each doubtful class was taken out rather than patched:
- **Where.** Once his final transcript is in hand: after the crisis pre-check and the read-through
  carry, before any route, prompt wait, router read ([[0097-router-run-reads]]) or model round
  (`service/cascade/PhoneCommands.kt`, called from `CascadeSession.answerTurn`). A miss sends the
  same words to the model as before.
- **What replaced Vosk's confidence (reading).** The matcher reads the cascade's own transcript, the
  one the model would act on, punctuation and capitals included: every word one command's, or a
  miss. There is no per-word confidence; what stands in for the 0.8 floor is the speech guard every
  transcript already passes before the model (noise and other languages dropped), plus a voiced clip
  for a one-word command, so a noise burst read as "Pause." is never acted on.
- **Eligibility (reading).** His first turn of a conversation he opened by a tap or the wake word,
  and only when nothing was said to him before it: no greeting or scripted hello played, no line
  queued for the model, no opener (`PhoneCommandConversation`). A tap opens on a chime with no
  words, so a tapped conversation qualifies; a woken one qualifies only when no greeting played
  before his first turn (he talked over it). **One exception: the cloud voice's listening cue.**
  It is a bundled line of a word or two ("Listening.", "Yes?") that asks nothing in particular, so
  it does not close the door, and a conversation woken onto it qualifies. "Skip it." after a
  greeting's question is an answer, not a skip. Not on a call, not in a re-woken
  conversation, not when the engine answers, not when an early draft already asked the model, not
  for words carried from an earlier clip. Later turns stay with the model.
- **Bluetooth (reading).** Over car Bluetooth too: on the cascade the phone decides every turn on
  every route. The Live-path limit below bound Live, where the server decided turns.
- **The set (reading).** Timers, alarms with a clear time of day, pause/resume/next/previous,
  volume, clearing ticked lines on a named list. **No screen is opened**: "open the garage" is the
  garage door's sentence, "show me my agenda" is another tool's, the spoken "Opening X." was an
  outcome nobody observed ([[0031-speech-honesty-clause]]), and the screen path skipped the turn's
  executor and its audit row. Dismissals are left to the cascade's own stop rule, which already
  closes in code and leaves "never mind" after a question to the model.
- **Misses on top of the shared matcher (reading).** The shared matcher is untouched, so Live reads
  as before; on the cascade these also miss (`service/cascade/PhoneCommandDoubts.kt`): a night word
  ("tonight", "at night") with an hour that would read as noon to 5 pm, and "evening" with 12 (read
  as noon); a pause, resume, skip or volume change while an alarm or timer is ringing (it may be
  meant for the ring, which neither tool touches); a transcript ending in a
  question mark unless it starts with can, could, would or will; any untick wording ("remove the
  tick from groceries"); "again" ("play that again"); two or three words said twice in a row ("ten
  minutes ten minutes"); a bare "go back".
- **Guards.** A hit runs the same tool call through the turn's own executor, so the write guard
  ([[0090-no-write-after-third-party-text]]), the one-word guard and the audit rows apply as to the
  model's call. A write the read-through carry would refuse misses before it runs, and the model
  refuses it in words. A refusal that ran nothing is never spoken; the model answers instead, once.
- **Speech.** The tool's own words ([[0031-speech-honesty-clause]]), in the cascade's voice with its
  fallbacks; a write that went through is told as the model loop tells one (its facts, then its
  words as the write's line), so a reply cut off owes the write and says it at the next thing said.
  The conversation then ends, as on Live, once those words have played: if he speaks again before
  its words begin playing, or with barge-in on, he is answered and the window stays open; with
  barge-in off (car Bluetooth, a call), speech over the words is not heard and the conversation
  closes, since the phone cannot tell his voice from its own. If the voice is lost before they
  play, the panel has them and the window opens again. An early draft never starts for words the matcher would
  take. The turn timing readout's path says the phone did it with no model.
- Live's wiring is unchanged.

**A closed set of simple commands is recognised and done on the phone, with no model:** timers,
alarms with a clear time of day, pause/resume/next/previous, volume, dismissal ("that's all",
"go to sleep", "quiet"), opening a named screen, clearing ticked lines on a named list. The first
turn of a tapped or woken conversation is held on the phone (`service/turn/HeldTurnSink.kt`),
read by Vosk against the command vocabulary (`service/local/LocalCommandGate.kt`) and matched by
`service/local/LocalCommandMatcher.kt`. A hit runs the same tool Alfred would call (ADR 0035), says
the tool's own words with on-device speech and ends the conversation. **A miss replays the held
turn to Live whole**, so Kevin never repeats himself. Behind the "Simple commands on the phone"
switch (Assistant settings), off until it has run on the phone. On the Live path, manual activity
only (not over car Bluetooth, where the server decided turns); the cascade's reading is above.

## Context

Kevin, 2026-11-10: *"we offload as much as we can to the phones own speech recognizer."* Each
Live generation re-bills the whole setup; a timer or a pause does not need a model.

## Decision

- The matcher reads words, not templates; walks the tokens once; and misses on any word it does
  not account for, any ambiguity, an unknown word or a confidence under 0.8. A confident wrong
  answer is the failure it is built against.
- The local path never asks a model and never claims more than the tool's own result.

## Consequences

- A hit costs no Live generation; a miss costs the hold (the recogniser's run, a fraction of a
  second) on top of today's turn.
- On the cascade (2026-12-05) a hit costs no model round at all. A miss costs the matcher's walk over
  the words (no hold, no second recogniser), and one more when the matcher took the words but the
  turn still missed (a one-word command from an unvoiced clip, words carried from an earlier clip, a
  guard's refusal, a refusal that ran nothing): no early draft was started for them, so the model starts from his end of turn with no
  head start.
- The vocabulary is a fixed list in code; a new command is a matcher change with its tests.
