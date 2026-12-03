# Ideas: interpreter and language coach
Saved Dec 2, 2026 from a chat with Kevin. IDEAS ONLY, not tickets and not committed work (feature freeze: ship the voice demo first).

Prompted by Google's Gemini 4 Live and Gemini 4 Live Translate (released Dec 2, 2026, developer preview).

## 1. Alfred as interpreter
Kevin's words: "Cant he becme like a real person translator. Like, hed say to the other person. Kevin would like a chicken salad etc. In spanish. And other peron talks he translates and speaks it back to me."

- Alfred interprets in the third person, like a human interpreter: Spanish to the other person ("Kevin quiere una ensalada de pollo"), English back to Kevin ("She says it comes with fries, is that ok?"). He can step in with his own lines ("they're asking if you're allergic to anything").
- Started and ended by voice: "Alfred, interpret with this person in Spanish" / "Alfred, stop". Afterwards Alfred can sum up or save the conversation.
- Two ways to build it:
  - **Cascade** (current voice path): an interpreter mode in Alfred's prompt. Cheap, fits the engine brain plan, a second or two more pause each way. Start here.
  - **Gemini 4 Live**: same prompt, faster (about 0.39s to first audio per Google) and more natural. Interpreting needs almost no tools, so Live's usual drawbacks for Legion (its own brain and tool loop, no code router, no verbatim readouts) barely matter here. Try it only if the cascade's pauses feel too slow at a counter.
- Gemini 4 Live Translate itself only does straight first-person translation (it repeats what each person says in the other language, about 2s behind, 70+ languages, about 3.7 cents a minute). It can't do the "Kevin would like..." style. Not checked: whether it lets you pick the output voice, or whether Burmese is supported.
- Other places it could fit: Alfred's shop calls in the staff's language with an English transcript for Kevin; Moose in the car on trips.

## 2. Alfred as Spanish coach
Kevin's words: "How about also like a language coach. Teaching me to speak spanish"

- Short spoken practice sessions with Alfred: role-plays of real moments (ordering food, small talk, asking directions), Alfred playing the other person, then gently correcting.
- Remembers what Kevin gets wrong and brings those words back later, using the engine's memory with decay as spaced repetition.
- Can tie into the interpreter: after an interpreted conversation, offer to practice the phrases that came up.
- Cascade first (cheap, text at every step makes corrections and tracking easy). A Live model hears the audio itself, so it could give better pronunciation feedback; worth comparing later.
