---
status: accepted
decided: 2026-10-27
decided-by: Kevin
source: "[[decisions#2026-10-27 - Voice: local end of turn (extend-only) and call-style barge-in (Kevin)]]"
tags: [adr]
---

# 64. The phone ends turns locally, and you can talk over Alfred

## Standing

**A phone conversation's turn ends on the phone, not on Gemini's server VAD**, and **on the phone
speaker or a wired headset the user can interrupt Alfred by talking**. Both are settings, both
default on (Settings > Assistant). Server VAD (900 ms, `START_SENSITIVITY_LOW`) is still what runs on
car Bluetooth, when Silero cannot load, or with the switch off.

- **End of turn:** Silero VAD v6.2 decides speech and silence. The turn ends after **700 ms** of
  silence. A Pipecat Smart Turn v3.2 check starts at 192 ms of silence. If it says "not done" before
  700 ms, the turn is held: checks run back to back until one says done, up to a 2.5 s cap. **Smart
  Turn can only extend a turn, never end one early** (Live; the cascade amended 2026-11-21, below).
  No Smart Turn means silence only.
- **Barge-in:** call-style audio (MODE_IN_COMMUNICATION, voice-communication playback and capture
  with AEC), only during a conversation. The mic stays open while Alfred speaks. Speech
  interrupts only when Silero is confident and above the reply's own echo for 256 ms of any
  512 ms (amended 2026-10-28, below). After two
  self-interrupts it turns off for that conversation, and the user is told so.
- **Off on car Bluetooth in v1.** Those sessions keep half-duplex and server VAD.
- **A write tool cancelled by an interruption is reported, never undone.**
- **An action runs once (bug fix, 2026-12-05; not an owner ruling).** On the cascade, words he
  starts before a reply is audible join the pending turn only when it called no tool or only reads.
  A turn that called anything else (a write, a skip, the volume, a timer, an alarm) is stopped as a
  barge-in stops it, or with barge-in off finishes first; its call is never run again. A cut one's
  record tells the next turn it is already done only when its result says it happened (not a draft,
  a count asked first, or a question with nothing done), and "sent, not confirmed" when it was sent
  with no word back or timed out (a router asked only to read records nothing), so the next turn
  neither says it happened nor sends it again unasked
  (`service/cascade/ActOnce.kt`).
- **A tap interrupts too (Kevin, 2026-11-10, [[0081-design-language-typeset]]):** a tap on the
  voice control while Alfred speaks runs this same interrupt (flush, "interrupted"), on every
  route including car Bluetooth, and hands the mic back.

## Context

Server VAD has one silence number for every pause. At 900 ms it cut Kevin off mid-thought and was
slow on short questions. Half-duplex meant Alfred could not be stopped by voice. The Live API accepts
`activityStart`/`activityEnd` only with server VAD disabled, so a content-aware end of turn has to
own both. On the A25, Smart Turn took p50 ~165 ms (4 threads) to 280-530 ms (2 threads), with a long
tail. That is too slow to end a turn faster than 700 ms of silence.

## Decision

Local end of turn with a 700 ms silence base, which Smart Turn may only extend. Call-style barge-in
on Silero plus a learned echo floor. Both on by default, off on Bluetooth. Code in
`app/src/main/java/com/kevin/legion/service/turn/`.

## Consequences

- The APK carries a second ONNX Runtime (about 34 MB of arm64 native code) and 11 MB of models,
  because sherpa-onnx's runtime is linked statically and exposes no general session API.
- While a conversation with barge-in runs, the phone is in call audio. The volume keys drive call
  volume, music may pause rather than duck, and dumb mode ignores this mode (`CallAudioMode.ownCommActive`).
- A barge-in starts an activity at once, with its pre-roll. If the trigger was Alfred's own echo,
  that echo is what the model hears. The self-interrupt cut-off limits how often this can happen;
  it does not prevent it.

## Amendment, 2026-10-28: the trigger is 256 ms of qualifying windows within 512 ms

The barge-in trigger was 256 ms of consecutive qualifying windows (Silero >= 0.8 and above the echo
threshold), one stray window tolerated. On the A25 in call mode (run 5, build `191266c2`) Kevin said
"stop" into the mic over a 12.6 s reply: Silero peaked at 1.00, the level at 30,560 against a
threshold of 3,000, and 27 windows qualified, but Silero's probability jitters across a short plosive
word, so the longest run was 224 ms, one window short, and the reply never stopped. **The gate now
fires when 8 of the last 16 windows (256 ms within 512 ms) qualify, in any order.** A backchannel of
under 256 ms still never fires, and two short ones more than a span apart never add up. A barge-in
now seeds Smart Turn's turn audio and the wire pre-roll with the whole span plus one window
(544 ms), so a word whose onset is up to 512 ms before the fire is not clipped. The self-interrupt
verdict is unchanged.

## Amendment, 2026-10-29: the echo floor learns the echo, not the user

On the A25 in call mode (run 6), the reply after a barge-in began while Kevin was still talking and
learned his voice as its echo (`echo_floor=9785 threshold=14677`); his next words reached 7 of the 8
windows a fire needs, at five times the threshold that had just fired. Every other run 5 and 6 reply
learned 400 to 550, yet each began at the 12,000 default (threshold 18,000). **Two rules now hold.**
For 1 s after the user was last known to be talking (a fire, speech during the verdict watch, or the
phone's `activityEnd`), a window Silero calls speech (>= 0.5) is not learned. And a reply starts from
the floor the previous reply learned in the same session; 12,000 applies only before any reply has
learned one. The trigger and the self-interrupt verdict are unchanged.

**Same day: a normal turn start sends 544 ms of pre-roll, not 400.** In run 5, "stop" said as a
reply ended reached the model as "top". By reading: a start confirms 224 ms after Silero's first
speech window, the ring also holds up to 100 ms of mic buffer after that window, and right after a
drain the policy does not listen for up to ~180 ms, so 400 ms reached only 76 to 176 ms before the
first counted window. 544 ms (the barge-in figure) reaches 220 to 320 ms. Every start now logs a
`pre_roll_ms=` line so the phone can confirm it. Silero's start threshold is unchanged.

## Amendment, 2026-11-21: on the cascade, a clear "done" ends the turn early

Applies to the cascade only; Live keeps the extend-only rule above. Since 2026-11-19 the cascade
already ended a turn at 500 ms of silence when Smart Turn's verdict before the base said "done"
(score >= 0.5). With Smart Turn on 4 threads, the first check (at 192 ms) now lands at 288 to 416 ms
of silence on the A25 (one cloud-voice session, n=23), so the reason this ADR gave for extend-only no
longer holds there.

- **The rule:** when the FIRST verdict of a silence scores **>= 0.95** and lands before 500 ms, the
  turn ends at 300 ms of silence, or on arrival if later. Logged `eot_reason=early eot_early=1
  score=<p>`.
- **Unchanged:** a silence that already heard "not done" keeps the 500 ms rule however high a later
  check scores; a verdict landing at or after 500 ms ends as before; the 700 ms base, the 2.5 s cap,
  silence-only without Smart Turn, and the laptop voice (its service ends turns; Smart Turn is off).
- **Why 0.95:** in that session the clear turns scored 0.97 to 0.98, and the two high verdicts he then
  talked past scored 0.94. The policy sees no words (cloud STT runs after the end), so the score is
  the only guard against a pause that sounds finished.
- **Off switch:** Settings > Assistant, "End clear turns sooner", default on; off restores the
  500 ms rule with no release.
- **Measured afterwards:** `eot_early_resumed=1 after_ms=<n>` is logged when he starts again within
  1.5 s of an early end, so drive logs give the real false-end rate. A false end that he talks past
  while its speech-to-text is still running is not merged into his next words today: the first half
  is answered on its own. That gap predates this rule (any end can open it); its fix is a separate
  change.

## Amendment, 2026-11-21: a 3 s echo warm-up before barge-in may fire

The platform echo canceller needs some playback to learn the room each time the echo path is new.
**For the first 3 s of reply audio played after call audio starts, or after its routed device
really changes, a span that would fire is ignored instead** (silence between replies does not count) (logged `bargein_ignored reason=warmup`): no
flush, no verdict watch, no self-interrupt count, and a voice that goes on fires once the 3 s are
over. This follows LiveKit, which starts its 3 s timer at the agent's first speech; Unmute also
ignores interruptions for its first 3 s.

- **A new path:** entering call audio; a speaker / earpiece / headset switch only when the routed
  communication device actually changes (a toggle tap that lands on the same device does not count);
  an output device plugged or pulled while barge-in is on, again only if the routed device moved.
- **"Reply audio played":** the first mic window that arrives while the conversation says playback
  is active (the reply, a filler or a wait line). The AudioTrack's playback head is not read for this
  yet; that signal arrives with the audio-player change.
- The trigger rules, the echo floor and the self-interrupt verdict above are unchanged. Live is
  unchanged.

## Amendment, 2026-12-04: on the cascade, a fire pauses a finished reply and his words decide

A cough, the TV or a door that fired the gate used to end the reply. Board card voice-bargein-resume
(Kevin's backlog) changes what a fire does, never when it fires: the phone's barge-in grace stays
none (Kevin, 2026-11-19, Q2).

- **A fire over a reply whose text is all written pauses it at once** (logged `barge_held`), and the
  utterance the fire started runs as usual. Nothing of that turn can still start a tool by then.
- **A blank transcript, or one the noise guard drops, plays the reply on** from the frame it paused
  at (`barge_resumed`); the utterance is dropped, and an engine turn is taken back.
- **Anything else is the cut this ADR always made** (`barge_cut`): words, a stop phrase by its
  words alone (a quiet one-word "Stop." the noise drop would catch still cuts the reply; the stop
  rule still decides whether the conversation ends), a transcriber failure, a tap. His turn's start
  and end run after it, in that order.
- **An interrupt word cuts by its words alone, however quiet** (Kevin's ruling, 2026-12-04; review r2
  M1): the whole utterance is "no", "wait", "hold on", the companion's name or another of
  `WakePhrases.INTERRUPTS`. After the cut his turn reads it like any other utterance: a quiet one is
  dropped as noise, so the phone says nothing and listens; a loud one is his turn, as before. A
  name of fewer than three letters never counts, and a blank name is the persona's own.
- **A cut on his words is never a self-interrupt** (2026-12-04 review follow-up M1). A quiet "no"
  leaves little speech after the fire, so its verdict reads as echo, and two of them turned barge-in
  off. A held fire's verdict still counts, but nothing turns off until the hold decides: a cut on a
  stop phrase or an interrupt word takes that fire's count back (`BargeInGate.settle`); a resume, a
  stale hold, a tap or any other cut keeps it. Echo and noise fires still count, and an unheld fire
  counts at its verdict as before. That quiet word is not a noise strike toward closing either (L3).
- **A quiet "no", "nope" or "nah" is his answer while one is awaited** (L2): after a question or
  while the engine holds a write for his yes, the noise drop keeps it, so it goes to the engine as his
  turn and the waiting write is dropped (`confirm_reply`: only a yes releases it). It only ever
  declines. "wait" and the name stay a cut and a listen.
- **A fire while the reply is still being written cuts at once**, as before.
- **After a resume the gate listens again** (`rearmed`), on the floor the reply has learned, so a
  real interruption over the rest of the reply still fires and is held and decided the same way.
  That second fire gets the same self-interrupt verdict, so an echo that fires it again counts
  toward the two that turn barge-in off. Turned off under a reply that played on, the phone leaves
  call audio only once that reply ends, so the rest of it is still heard.
- **A hold never waits on nothing:** no utterance of his 1 s after the fire, or no decision by the
  28 s utterance cap, cuts (`barge_decided cut=no_utterance` / `no_decision`).
- **What he heard stays true on the engine:** the phone notes `heard_until` at the hold and takes it
  back on a resume; the engine stores the cut only at the held turn's go, never on a take. A
  decision on a held turn carries the note too, so a stop's take or a late go still stores it, and
  the phone sends it until a turn that carried it is answered.
- The trigger rules, the echo floor, the warm-up and the self-interrupt verdict are unchanged. Live
  is unchanged. Code: `service/cascade/BargeHold.kt`.

## Amendment, 2026-12-07: a lower early bar when his words agree, and answers start on the streamed guess

Kevin, asked about the wait after he stops talking: *"can u take on 1 and 2?"* (1: start thinking
early, 2: drop the 95% bar to around 80%). Cascade only; Live and the laptop voice are unchanged.

- **The lower bar:** the first verdict of a silence also counts as clear at **>= 0.80** when the turn
  has at least 600 ms of speech AND the streaming transcriber's running guess has caught up with his
  last speech and does not end on a word that leaves the sentence open ("and", "the", "to", "my", a
  filler...; `service/turn/TurnWords.kt`). Otherwise the bar stays **0.95**. Logged
  `eot_early_bar=0.80` or `0.95` beside `eot_early=1`.
- **Why not 0.80 on the score alone:** every false early end on record scored 0.94 (the two talked
  past on 2026-11-21, the two short-start fragments on 12-04). The 600 ms floor closes the short-start
  shape; the words close the mid-sentence pause. Without a streamed guess (batch speech-to-text,
  another language) the words never agree and nothing changes.
- **Answers start on the guess:** with "Answer sooner" on and streamed speech-to-text, the model is
  asked on the running guess after 300 ms of quiet, and again at the end of turn if nothing started in
  the pause. Nothing is heard and no tool runs until the final transcript says the same words
  (case and punctuation aside); speech after the draft started, or a guess that changes, drops it.
  At most three drafts an utterance, each one text-model call and no second transcription; a dropped
  one is costed as discarded (`spec_start trigger=stream`, `spec_kept`, `spec_discard reason=`).
- **Not measured yet:** a guess that lags a whole word behind his speech can still pass the words
  check. `eot_early_resumed=1` in a drive log, read with `eot_early_bar=0.80`, gives the real false-end
  rate of the lower bar. Off switches: "End clear turns sooner" (both bars) and "Answer sooner".
