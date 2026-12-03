"""The canary scan for mail (ADR 0099 rule 1, sprint 3b T4): invented tokens put in every field a
mail tool could return or be given, then a scan of everything the engine stores or says.

Not a test module (no `test_` prefix): `test_agents_mail_redaction.py` runs it against fake tools
standing in for the mail tools, and `test_agents_mail_tools.py` against the real ones over a fake
Gmail transport. One token PER FIELD, so a leak names its field.

What is scanned, and what is allowed:
- **Every table** of the `public` and `django` schemas, as `row_to_json(t)::text` (so every column
  of every type, and a table a later change adds), not only the `agents_*` tables the older scan
  (`test_agents_outside_text.py`) reads.
- **The captured log** at DEBUG, and every event of the turn other than a `sentence`: the live
  answer may say what he asked to hear (plan 1119 section 5), nothing else the engine emits may
  carry it: not `done`, not a `tool` event, not a fact.
- **Allowed**: the opaque Gmail draft id in `agents_conversation.mail_draft` and nowhere else
  (Kevin, 2026-12-02, D-M2). A caller says so with `allow={"draft_id"}`; that token is then
  allowed in that one column and in no other.
"""

from __future__ import annotations

from django.db import connection

SCHEMAS = ("public", "django")

# One token per field. `query` and `draft_body` are what the MODEL passes in a call's arguments
# (a search query can be personal; a draft's body is his own words): they are mail-tool arguments,
# dropped from every trace. The others are what Gmail returns.
TOKENS = {
    "sender": "CNRY-sender-7a1",
    "subject": "CNRY-subject-7a2",
    "snippet": "CNRY-snippet-7a3",
    "body": "CNRY-body-7a4",
    "message_id": "CNRY-msgid-7a5",
    "thread_id": "CNRY-thread-7a6",
    "query": "CNRY-query-7a7",
    "draft_body": "CNRY-draftbody-7a8",
    "draft_id": "CNRY-draftid-7a9",
    "recipient": "CNRY-recipient-7b1",
}

DRAFT_ID_HOME = ("public", "agents_conversation", "mail_draft")


def _tables() -> list[tuple[str, str]]:
    with connection.cursor() as cursor:
        cursor.execute(
            "select table_schema, table_name from information_schema.tables "
            "where table_schema = any(%s) and table_type = 'BASE TABLE' order by 1, 2",
            [list(SCHEMAS)],
        )
        return cursor.fetchall()


def scan_tables(tokens: dict[str, str] | None = None, allow=frozenset()) -> list[str]:
    """Every `schema.table:token-name` whose rows hold a token, minus the one allowed home of the
    draft id (`allow` containing "draft_id" lets that token sit in `DRAFT_ID_HOME`'s table, and the
    column is checked separately by `draft_id_columns`)."""
    tokens = tokens or TOKENS
    patterns = [f"%{value}%" for value in tokens.values()]
    found = []
    with connection.cursor() as cursor:
        for schema, table in _tables():
            cursor.execute(
                f'select row_to_json(t)::text from "{schema}"."{table}" t '  # noqa: S608
                "where row_to_json(t)::text like any(%s)",
                [patterns],
            )
            rows = [r[0] for r in cursor.fetchall()]
            for name, value in tokens.items():
                if not any(value in row for row in rows):
                    continue
                home = (schema, table) == DRAFT_ID_HOME[:2]
                if name == "draft_id" and "draft_id" in allow and home:
                    continue
                found.append(f"{schema}.{table}:{name}")
    return found


def draft_id_columns(tokens: dict[str, str] | None = None) -> list[str]:
    """The `agents_conversation` columns holding the draft id: only `mail_draft` may."""
    value = (tokens or TOKENS)["draft_id"]
    with connection.cursor() as cursor:
        cursor.execute(
            "select column_name from information_schema.columns where table_name = %s",
            [DRAFT_ID_HOME[1]],
        )
        columns = [c[0] for c in cursor.fetchall()]
        held = []
        for column in columns:
            cursor.execute(
                f'select count(*) from "{DRAFT_ID_HOME[1]}" '  # noqa: S608
                f'where "{column}"::text like %s',
                [f"%{value}%"],
            )
            if cursor.fetchone()[0]:
                held.append(column)
    return held


def in_events(events, tokens: dict[str, str] | None = None) -> list[str]:
    """`kind:token-name` for every non-`sentence` event that carries a token."""
    found = []
    for kind, data in events:
        if kind == "sentence":
            continue
        text = str(data)
        found += [f"{kind}:{name}" for name, value in (tokens or TOKENS).items() if value in text]
    return found


def in_text(text: str, tokens: dict[str, str] | None = None) -> list[str]:
    return [name for name, value in (tokens or TOKENS).items() if value in text]
