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

**AMENDED 2026-12-05 (Kevin): the phone's cascade does it too.** The cascade is the phone's voice
([[0092-phone-voice-is-a-cascade-live-retired]], [[0105-on-the-phone-the-brain-and-speech-stay-on-the-phone]]),
and until now the switch reached only the Live path. Standing for the cascade:
- **Where.** Once his final transcript is in hand: after the crisis pre-check and the read-through
  carry, before any route, prompt wait, router read ([[0097-router-run-reads]]) or model round
  (`service/cascade/PhoneCommands.kt`, called from `CascadeSession.answerTurn`). A miss changes
  nothing: the same words go to the model as before, after one walk of the matcher over them.
- **What replaced Vosk's confidence.** The matcher reads the cascade's own transcript, the one the
  model would act on, punctuation and capitals included: every word one command's, or a miss. There
  is no per-word confidence; what stands in for the 0.8 floor is the speech guard every transcript
  already passes before the model (noise and other languages dropped), plus a voiced clip for a
  one-word command, so a noise burst read as "Pause." is never acted on.
- **Eligibility.** His first turn of a conversation he opened by a tap or the wake word. Not after an
  opener, not on a call, not in a re-woken conversation, not when the engine answers, not when an
  early draft already asked the model, not for words carried from an earlier clip. Later turns stay
  with the model: "Next." after the first of three events is an answer, not a skip. Over car
  Bluetooth too: on the cascade the phone decides every turn on every route.
- **Stricter than Live.** Dismissals are left to the cascade's own stop rule, which already closes
  in code and leaves "never mind" after a question to the model. A screen asked for with "go",
  "take" or "bring" misses ("take me home" is a drive), and so does a bare "go back".
- **Guards.** A hit runs the same tool call through the turn's own executor, so the write guard
  ([[0090-no-write-after-third-party-text]]), the one-word guard and the audit rows apply as to the
  model's call. A write the read-through carry would refuse misses before it runs, and the model
  refuses it in words. A refusal that ran nothing is never spoken; the model answers instead.
- **Speech.** The tool's own words ([[0031-speech-honesty-clause]]), in the cascade's voice with its
  fallbacks; the conversation then ends, as on Live. An early draft never starts for words the
  matcher would take. The turn timing readout's path says the phone did it with no model.
- Live's wiring is unchanged.

**A closed set of simple commands is recognised and done on the phone, with no model:** timers,
alarms with a clear time of day, pause/resume/next/previous, volume, dismissal ("that's all",
"go to sleep", "quiet"), opening a named screen, clearing ticked lines on a named list. The first
turn of a tapped or woken conversation is held on the phone (`service/turn/HeldTurnSink.kt`),
read by Vosk against the command vocabulary (`service/local/LocalCommandGate.kt`) and matched by
`service/local/LocalCommandMatcher.kt`. A hit runs the same tool Alfred would call (ADR 0035), says
the tool's own words with on-device speech and ends the conversation. **A miss replays the held
turn to Live whole**, so Kevin never repeats himself. Behind the "Simple commands on the phone"
switch (Assistant settings), off until it has run on the phone; manual activity only (not over car
Bluetooth, where the server decides turns).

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
- On the cascade (2026-12-05) a hit costs no model round at all, and a miss costs nothing beyond the
  matcher's walk over the words: no hold, no second recogniser.
- The vocabulary is a fixed list in code; a new command is a matcher change with its tests.
