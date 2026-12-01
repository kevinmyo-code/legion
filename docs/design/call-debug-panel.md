# Call debug and audit panel (ticket 522)

Beside the store-rep call on `/try`: what a voice-AI team wants to see from a call. Decisions only.

## What I looked at (2026-12-01)

- Vapi docs, "Debugging voice agents" (`docs.vapi.ai/debugging`) and "Call ended reasons"
  (`docs.vapi.ai/calls/call-ended-reason`). Read in a browser. Their dashboard (call logs, live test
  transcript) is behind a login, so I did not see it and describe nothing of its screen.
- Retell docs: the pages I guessed returned 404; I did not reach a debug page. No claim taken from it.
- No screenshots of those products are kept: the browser tool could not save outside the repo, and the
  trade dress is theirs anyway.

## What I took

- A call has ONE end reason, named in words, and it is on the page (their "ended reason" column).
- Quick-diagnosis framing: tool results and errors are shown beside the transcript, not on another tab.
- The transcript of the turn, the tool call and its result are one unit; a failed or refused tool is a
  row like any other, with its outcome word.
- Test in the product with a live transcript: the panel updates while the call runs (poll, 2 s).

## Decisions

- Source is the visit's own conversation record, already stored per visit, plus ONE extra line per turn
  (`turn_debug`, written in the batch that already carries the turn). No new table, no new model call.
- Poll, not a stream: Cloud Run has several workers and instances.
- A quiet poll (cursor = conversation id and line count) reads one record head and writes nothing;
  the request's own session, visit-token and membership lookups come on top. The body is never read.
- What a tool row shows (as shipped in #522, `e350311cc`, following #475's rule with no exception):
  the tool NAME, its outcome word and its time in ms. Never a tool's arguments or reply. The
  transcript shows the visitor's own words, and for the assistant only how many characters it said,
  never its words. Each tool row is labelled by source: the made-up shop and the throwaway household
  are invented (ADR 0069); the guide's answers about Kevin are his published profile, not invented;
  the real public tools (`vehicle_recalls`, `web_search`, `legion_docs`) are labelled real, public
  data from outside LEGION.
- A guard is named and counted, never the sentence it blocked.
- Cost: NOT shown. Kevin's 2026-11-19 ruling hides cost from recruiters and he has not ruled since;
  showing it is pending his word. Neither the panel nor the download carries a cost figure.
- Barge-in: no "switched off" note. A reply cut short is listed as an event with its source
  (`interrupted`, `source: ...`).
- Said in words, always visible: no streamed STT partials on this path, the record never keeps tool
  arguments, tool replies or the assistant's words, end-of-speech detection is not timed.
- Empty states are sentences: no call yet, waiting for a call, no turn finished, feed unreachable.
- Phone width: collapsed `<details>`, tables scroll inside their own box, nothing widens the page.

Screenshots (mocked API, real browser): `C:\Users\kevin\.legion\reports\demo-522\`.
