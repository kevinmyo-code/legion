---
title: "Sprint 1: Memory"
tags: [docs, process, sprint]
---

# Sprint 1: Memory

**Goal:** Alfred and Moose remember across chats, live on the deployed engine.

**Dates:** 2026-11-28 to 2026-12-12 (two weeks).

**Label:** `sprint:1-memory`. Process: [[sprint-process]].

## Already landed on dev before the sprint

Save every turn (#450), the chat-end summary (#451), hourly dreaming consolidation, the last two
summaries loaded into a new chat (#452), and the model no longer choosing what to save (#454). None
of it reaches Kevin until the engine is deployed.

## Tickets

| # | Ticket | Why it is in |
|---|---|---|
| #489 | Let Alfred and Moose search past chats (summaries first, then that chat's turns) | Kevin put it in this sprint, 2026-11-28 |
| #315 | memory-and-vault 14: acceptance run | Proves the memory work on the phone |
| #493 | Engine deploy: ship the memory work to Cloud Run | The goal is not met until the engine is deployed |
| #272 | memory-and-vault 07: hybrid recall, embeddings | Recall quality; stretch if time allows |

## The engine deploy (#493)

The memory work above only reaches Alfred and Moose once the engine is deployed. Blocked
2026-11-28: the live Cloud Run revision does not match the one on record, and Kevin is getting the
revision details from his laptop. The deploy needs his word.

## Left out on purpose

- #460 to #463 and #478 (crisis memory): parked by Kevin 2026-11-26.
- #267 (worker memory tools on the Alienware): Kevin ruled the Alienware worker workflows are not
  needed, 2026-11-28.
- #333 (vault entry from the web desk): parked by Kevin 2026-11-05.

## Review

Written at the end of the sprint: what shipped, what carried over and why, the next goal.
