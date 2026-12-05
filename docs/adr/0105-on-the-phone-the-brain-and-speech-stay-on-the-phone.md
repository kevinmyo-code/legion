---
status: accepted
decided: 2026-12-04
amended: 2026-12-05
decided-by: Kevin
source: "[[decisions#2026-12-04 - On the phone, Alfred's brain and speech stay on the phone (Kevin)]]"
tags: [adr]
---

# 105. On the phone, Alfred's brain and speech stay on the phone; the engine is data

## Standing

**AMENDED 2026-12-05 (Kevin):** the phone's full set of router reads is settled in [[0097-router-run-reads]]'s 2026-12-05 amendment. Cars and body wait for a read-only path, free-text searches are not router reads, and the brief is the one news read.

**On the phone, the brain and speech run on the phone.** The phone's own cascade answers every voice turn: speech-to-text, the Gemini text model with tools, text-to-speech ([[0092-phone-voice-is-a-cascade-live-retired]]). The engine is the system of record and the data API ([[0044-django-is-the-engine]]). This covers the phone (`app/`) only.

Kevin, 2026-12-04: *"yeah we gonna keep brain on the phone. the engine warm up and the latency is not acceptable. lets focus on making the phone voice faster. like at least 2x faster"*.

What this reverses, for the phone only:
- [[0095-alfreds-brain-runs-on-the-engine]]: the phone is not a thin limb. Its prompt, routing and model-plus-tools loop stay on the phone. "There is no fallback brain on the phone" does not hold: the phone's loop is the brain. The list of what "retires from the phone" does not retire.
- [[0098-limbs-device-contract-and-relay]]: the phone's own voice turns do not go through the relay, because its own loop runs its own tools. 0104's amendment to 0098 (the crisis pre-check leaves the limbs) does not reach the phone. The rest of the limb contract (device token, manifest) is unchanged.
- [[0104-one-voice-speech-on-the-engine-shared-voice-module]]: speech-to-text and text-to-speech do not move to the engine for the phone. The phone's engine voice path stays behind the "Answer on the engine" setting, off for Kevin, and the phone's own loop does not retire.

What still stands:
- **The engine brain exists** and stays as built (0095, 0096, 0100). Whether its code is deleted or kept dark is **not ruled**.
- **The web assistant and the head unit are not ruled.** Whether their brain and speech stay on the engine is open. Ask Kevin before changing either.
- **The crisis pre-check stays on the phone while speech is on the phone.** This follows 0104's own words: "Until a client's engine voice client ships, that client's own pre-check stays." The phone's engine voice path is not the phone's voice, so `ai/CrisisDetector.kt` keeps running on the phone ([[0026-crisis-detector-boundary]]).
- **The engine stays the only writer** (0044). The phone reads from Room, queues writes, and says so in words when the engine is down.
- **Router-run reads run on the phone's loop too** ([[0097-router-run-reads]], amended the same day).

## Context

On 2026-12-04 the engine-brain voice was slow and failed on real list edits. The same day, an on-device test on the A25 timed both paths with the same clips (report `latency-phone-vs-engine-1204.md`). First real sentence came 3.2 to 4.5 s after the end of turn on the phone loop, against 4.0 to 7.9 s through the engine. An engine cold start took about 20 s. Kevin had already refused a warm instance on cost.

His words, in order: *"Engine for data. Voice on phone ? The same cascade , streaming stt etc."*, then the ruling above.

## Decision

- **The phone's loop is the brain on the phone.** No phone work moves voice to the engine.
- **Make the phone voice at least 2x faster.** Rulings that serve it, all 2026-12-04:
  - *"turn transcribe as i speak on by default."*: streaming speech-to-text on the phone, on by default.
  - On code running the obvious read before the model, answers code says, and a time stamp on every turn: *"yeah not everything needs tools and be that strict. go with ur pick."*
  - *"ok lets try flash lite. today we save costs. keep our gemini key. so cloud = gemini, local = kyutai"*: no new voice vendor. Cloud voice is Gemini on the household's own key; the local voice is the laptop's Kyutai.
  - *"i waht the full set added once first version lands"*: once the first phone router reads land, they extend to money, cars, body, shopping, memory, the brief, other named lists and follow-ups. Of these, cars and body wait until each has a read-only path, and shopping and memory mean the grocery list and the list of all memories, never a search by item or subject ([[0097-router-run-reads]], 2026-12-05). The limits stay: never mail, web or news, the brief excepted (it marks the turn read-through); never a write; not a vague ask; never the ID vault.
- **The "Answer on the engine" setting stays in the app.** It is off for Kevin. Whether it goes is part of the open question on the engine brain's code.

## Consequences

- **Two router rule tables.** The phone has one in Kotlin and the engine has one in Python. The plan pick Kevin accepted (plan Q1(d)) was one table, served by the engine as data. The phone build ported the rule to Kotlin instead; that is the builder's deviation, not a ruling. One fixture, `shared/router-reads/phrasings.txt`, is read by tests on both sides. It does not keep them fully in step:
  - the engine's test runs the fixture with wide reads on only; the engine's own sentences (`server/tests/data/router_reads_misroutes.txt`) run with wide reads on and off;
  - rows marked `engine=` record where the engine reads something else today: a read the phone runs and the engine does not (`engine=none`), or one the engine runs and the phone does not (a greeting or "please" around the ask, "the calendar", "this Friday").
- **Fixed 2026-12-05: the engine's live narrow rule read the wrong thing** (review `phone-router-reads-review-r2.md`, F1; [[0097-router-run-reads]]'s 2026-12-05 fix). None of these reads the wrong thing now; each reads nothing, but for the to-do list and reminders, which with wide reads on read the list:
  - "day after tomorrow" reads tomorrow;
  - a named date, "Christmas" or "in two days" reads today;
  - "what's on my to-do list" and "reminders" read the calendar;
  - "what's due on my credit card" and "what do I have for dinner" read the calendar;
  - an ask about another member's calendar reads Kevin's.
- **Amended:**
  - [[0092-phone-voice-is-a-cascade-live-retired]]: its text model, tools and speech stay on the phone.
  - [[0093-voice-agenda-block-is-a-bounded-push-exception]]: the block does not retire with the phone loop. By plan pick Q1(c), it stays until router reads cover today's asks, then retires.
  - [[0095-alfreds-brain-runs-on-the-engine]], [[0098-limbs-device-contract-and-relay]], [[0104-one-voice-speech-on-the-engine-shared-voice-module]]: as listed under Standing.
  - [[0097-router-run-reads]]: router-run reads extend to the phone's loop.
