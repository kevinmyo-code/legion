# Claude session worker

Map `.scratch/claude-session/`, ticket 04. One worker per laptop lets Alfred hand tasks to Claude
Code on that laptop, on whichever account its `claude` CLI is logged into (ruling 1). Python 3.11+,
stdlib only. No `ANTHROPIC_API_KEY` (the worker strips it from the child), never
`bypassPermissions`.

## Shape

```
Task Scheduler "LEGION Claude session" (at logon, runs through a lock, pythonw.exe)
  worker.py           heartbeat 60 s, claim, keep-awake on mains, cancel, 30 min cap, uploads
    session.py        claude -p --input-format stream-json --output-format stream-json --verbose
                        --permission-mode dontAsk --permission-prompts none
                        --settings %APPDATA%\legion-claude\worker-settings.json  (absolute)
                        --setting-sources project,local   (Kevin's user hooks/plugins stay out)
                        --append-system-prompt <main_session_prompt.md>
                        --add-dir <each fixed drive | the repos root>
                        --allowedTools Bash PowerShell Read Write Edit Glob Grep Agent TaskStop [WebFetch WebSearch]
                        --session-id <uuid> (new day) | --resume <uuid> (restart)
      helpers finish with:  python report.py --task N --status done|failed|needs_confirmation ...
      helpers send mail with: python send_mail.py --task N --token T ...   (only with a token)
      helpers ship with: python ship.py ask ... / ship.py run --task N --token T   (only after Kevin's yes)
      helpers open a PR with: python open_pr.py ask ... / open_pr.py run --task N --token T   (Kevin's yes per PR; never merges)
      helpers read his own ticket with: python open_pr.py ticket --task N --number M   (title and body only; no taint)
      helpers build with: python build_lock.py --task N --cwd <dir> -- <gradle or suite>
      helpers reach Kevin's sessions with: python sessions.py list|read|ask ... / send --token T
    asklist_hook.py   PreToolUse hook, only in worker-settings.json, never in ~/.claude/settings.json
```

| File | What |
|---|---|
| `worker.py` | The loop. `--check` validates the config and prints the command shape. |
| `session.py` | Builds the command, child env (strips `CLAUDECODE`, `CLAUDE_CODE_*`, `ANTHROPIC_API_KEY`), reads stream-json. |
| `engine_client.py` | `/api/claude/` worker endpoints (heartbeat, claim, finish, files). |
| `report.py` | How a helper finishes a task. Refuses `needs_confirmation` without `--question`. |
| `send_mail.py` | Alfred's Gmail over SMTP. Refuses without the worker's confirmation token; Kevin cc'd. |
| `asklist_hook.py` | Ruling 6 ask list and ruling 5 work-laptop scope; push, deploy, publish and gcloud only through `ship.py` / `undo.py`; `work\.claude` is Kevin's; the worker's own files are never a helper's. Fails closed. |
| `ship.py` | The ship step (map alfred-builds, ticket 03): `ask` prints "Ready: ... Ship it?", `run --token` rebases, tests, merges and pushes dev and main, deploys the engine, publishes the phone (`tools/release_apk.py`), adds a book. History in `work\ships.jsonl`. |
| `undo.py` | Undo the last ship (ticket 05): traffic back a revision plus a revert on dev, the previous phone build republished, a book removed. |
| `build_lock.py` | One build at a time with a heat check from laptopctl's agent (ticket 08). Each Gradle step also takes the laptop's shared mkdir lock (config `gradle_lock`), runs with `--max-workers=1 --build-cache` and a stable private daemon registry, and leaves the daemon warm: never `--stop` (2026-11-09). |
| `warm_worktree.py` | One warm LEGION worktree, `work\warm\wt`, reset per task and keeping its build outputs, so a task's compile is incremental, not cold (task 7's first build took 24 min). Leased to one task at a time; a question holds it for the follow-up that ships it. `prepare` seeds it. |
| `workflows.py` | Worker workflows (map worker-workflows, ADR 0067 amended 2026-11-10): the `workflow.json` sidecar beside a private skill, its lint (`--lint <skills dir>`), the engine copy and hash, and the phrase matcher the engine ports. The worker re-reads the sidecars every 5 minutes and sends the catalog only when the engine holds another hash. |
| `to_pdf.py` | A task's own HTML or Markdown to a PDF beside it, allowed after a web read (2026-11-22). Prints a sanitised copy with the laptop's headless Edge: a `default-src 'none'` CSP, no DNS, no proxy, a throwaway profile. |
| `integrity.py` | Review round 4c: sha256 manifest of this folder's `.py` files, kept outside it (`<root>/code-manifest.json`). `--write` after each deploy of this folder; the worker checks it at start and every heartbeat (`code_intact` in health), the hook before every contained script (none runs on a mismatch, an extra file or no manifest). |
| `main_session_prompt.md` | The main session's appended system prompt. |
| `install.ps1` / `uninstall.ps1` / `status.ps1` | Kevin runs these by hand. |
| `open_pr.py` | Issue 550. `ask` checks, pushes nothing, pins a plan (head, title, summary, same store and hash as `sessions.py`) and prints the read-back for Kevin's yes; `run --token` (the worker's `open_pr` token for that plan) pushes the task's own warm-worktree branch (from the lease, never an argument) to `up/<branch>`, no force, and opens a PR against `dev` of `kevinmyo-code/legion`; prints number, URL, commits, files. The whole description (at most 600 characters) is read back and published, nothing past it; the bound commit is what is pushed; names are read from the net diff NUL-separated; a branch holding a merge commit is refused; every git call runs with system/global config off and the risky keys overridden, and a worktree whose own config can run a command is refused. `ticket --number` prints the title and body (bounded) of an issue Kevin's own account wrote in that repo (an account, not his own words: every agent shares the login), never comments, other authors, other repos or PRs, and does not taint the task. Refuses: a work laptop, a task not asked by Kevin, a task that read untrusted content, a non-`feat/`/`fix/` branch, another repo, uncommitted or empty work, `.github/`, secret names or content, a remote `up/` branch it does not contain. Never merges, approves, labels or deploys. Hook: allowed alone like `send_mail.py`; raw `git push` and `gh pr` stay denied. |
| `gitworld.py` | The one place `open_pr.py` runs git and gh (review M2): system and global git config off, the system keys needed to read this checkout (autocrlf, symlinks, TLS backend) carried over by name, `-c` overrides on the keys that run commands, the `manager` credential helper by name, no `GIT_*` or `GH_*` inherited (PATH, HOME and GH_CONFIG_DIR set explicitly), and an allowlist of repo-config keys: any other key (gpg.program, log.showSignature, pager, ssh, include, ...) refuses the worktree. Replace objects are off on every call (`--no-replace-objects`, `GIT_NO_REPLACE_OBJECTS`), and `open_pr.py` refuses a repo holding `refs/replace/*` or `info/grafts`. |
| `sessions.py` | Kevin's other Claude Code sessions (alfred-sessions, 2026-11-22): `list`, `read` (a bounded text-only excerpt; taints the task; never the worker's own sessions), `ask` (stores the send plan in `sends/`, the worker writes the card from it), `send --token` (Kevin's yes to that card only; runs the courier). Also lists the mailbox roles (config `mailbox_dir`, default `~/.legion/mailbox`) as kind `mailbox`; `ask`/`send` to one writes the planned text as ONE new `<time>-alfred.md` in an existing role folder, same plan hash and yes token, no courier; a task that read untrusted content queues none (ask and send both refuse). |
| `courier_hook.py` | The courier's PreToolUse gate: SendMessage passes once, only with exactly the planned target and text. Fails closed. |
| `fake_claude.py`, `fake_engine.py`, `test_*.py` | Tests. Never the real CLI, never real mail. |

## Install (Kevin, by hand)

1. Claude Code installed and logged in (`claude`, then `/login`) as Kevin's Windows user.
2. Python 3.11+ on PATH (`pythonw.exe` beside `python.exe`).
3. From the repo root:

   ```
   .\tools\claude_session\install.ps1 -Name Alienware -Scope full -StartNow
   .\tools\claude_session\install.ps1 -Name "work laptop" -Scope listed -ReposRoot C:\repos -StartNow
   ```

   It asks for the LEGION email and password once and trades them for a device token at
   `POST <engine>/api/auth/login` with `{email, password, device_name: "claude-session-<name>"}`
   (`server/household/views.py` `LoginView`; the reply's `token` is shown once and only its hash is
   stored server-side). The token goes into `%APPDATA%\legion-claude\config.json`, readable by
   Kevin's account only. Revoke it from LEGION's devices list (`/api/auth/devices`) when a laptop
   is retired.
4. Optional: Alfred's Gmail address, a Google app password for it, and Kevin's own address.
   Without them `send_mail.py` refuses and says so. The work laptop only mails Kevin himself,
   summary text only, no attachments (ruling 18).
5. **Lid:** Control Panel > Power Options > Choose what closing the lid does > Plugged in:
   **Do nothing.** The worker holds `SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED)`
   while on mains, which stops idle sleep but not lid-close sleep.

`status.ps1` shows the task, config (no secrets), session and the log tail. `uninstall.ps1
[-Purge]` removes the task (and with `-Purge` the config folder).

## Config (`%APPDATA%\legion-claude\config.json`)

| Key | |
|---|---|
| `name` | Spoken name: `Alienware`, `work laptop` |
| `scope` | `full` (every fixed drive, read and write) or `listed` (repos root only, summaries only) |
| `engine_url`, `token` | Engine base URL and device token |
| `repos_root` | `listed` only |
| `mail` | `{address, app_password, kevin, smtp_host, smtp_port}`; on `listed` only text to `kevin`. Whether it is set rides every heartbeat as `can_mail`; without it the engine sends "email it to me" results to the phone |
| optional | `claude_cmd`, `heartbeat_s`, `task_cap_s`, `hang_s`, `add_dirs`, `keep_awake` |
| workflows, optional | `skills_dir` (default `work\.claude\skills`), `workflow_reports` (default `%USERPROFILE%\.legion\reports`, one folder per workflow, dated reports kept 180 days), `task_log` (default `%USERPROFILE%\.legion\task-log.jsonl`, one line per finished task with its request text, kept 180 days, read only by the workflow miner), `agent_rules`, `catalog_s` (300) |
| sessions, optional | `sessions_deny` (session names or folder names this laptop never lists, reads or sends to), `session_reply_watch` (`true` to hold a delivered message's task open while that session answers, then send a summary of its reply; **off unless the key is exactly `true`**, because the phone speaks a task result without a read-through mark) |
| containment, optional | `untrusted_paths` (folders whose files taint a task that reads them, e.g. Downloads), `egress_allow` (extra hosts shell commands may reach, beside github, the engine, pypi and npm), `download_hosts` (where `fetch_file.py` may download from; default free-book sources and GitHub) |

## Sessions reporter hooks (ticket 06)

`session_hook.py` runs from SessionStart, UserPromptSubmit, Notification, Stop and SessionEnd hooks
in Kevin's own `~/.claude/settings.json` and POSTs `sessions/` with state `working`, `working`,
`waiting`, `idle`, `ended`. Same config and token as the worker. `full` sends the first 120
characters of the prompt; `listed` sends none. 2 s timeout, always exits 0, prints nothing. No
config: does nothing. The worker's own session sets `LEGION_CLAUDE_WORKER=1` and is skipped.

`install.ps1` asks before merging the hooks in (`-SessionHooks` / `-NoSessionHooks` to skip the
question); it keeps existing hooks, writes `settings.json.bak-<stamp>`, and is safe to re-run.
The command is written with forward slashes (`C:/Users/.../pythonw.exe C:/.../session_hook.py`):
Claude Code runs hooks through Git Bash, which eats backslashes. `uninstall.ps1` removes only entries whose command names `session_hook.py`. By hand:
`python session_hook.py --install-settings <path>` / `--uninstall-settings <path>`.

## Rules it enforces

- **report.py is the truth**, not the main session's chat. A helper that ends without reporting
  becomes `failed` "The helper stopped without reporting a result."
- **Cancel and the 30 minute cap** send `[cancel N]` / `[stop N]` asking the main session to
  `TaskStop` that one helper, and finish the task in words (`cancelled` or `failed`). Kill and `--resume` only when
  the main session does not answer for 10 minutes.
- **Worker-update procedure: a tree move or a prompt change forces a new session.** The worker stores a
  hash of the main prompt (and this folder's path) in `state.json`; a restart resumes only when it matches,
  else the log says `main session started (new: prompt changed)`. A resumed session keeps the prompt it
  was created with, and the hook trusts `report.py` only at its own folder, so a stale prompt means every
  report is refused (#557). After an update, check that log line. State from before this change has no
  hash and starts one new session.
- **Restart:** the worker resumes the same session id the same day; tasks running at the restart
  are finished `failed` (helpers die with the process). Not re-sent: a re-run could repeat a send.
- **Rotation:** a new session id each day, at the first idle moment. Follow-ups carry the parent
  task's request, result or question in the message, so continuity does not need the old session.
- **Confirmations:** a follow-up with `parent` and `confirms: true` (the phone sets it when Kevin
  answered a `needs_confirmation` task) gets a `kind: yes` token for that task: the hook lets that task's helper through the ask list and
  `send_mail.py` may send once, Kevin cc'd. A task with `deliver: "email_self"` (ruling 17) gets a
  `kind: email_self` token: one mail to Kevin's own address, nothing else.
- **Uploads:** only files the engine marks requested **and** the task listed with `--found`, at
  most 25 MB. The work laptop never uploads and never sends `found`.
- **Heartbeat `progress`:** each running task's latest helper step (`system/task_progress`
  description), 120 characters at most, held in memory only.
- **Containment** (architecture upgrade 2, 2026-11-10; `containment.py`): a task that read mail,
  the web or an untrusted file loses the shell (except this folder's report, mail, ship, undo,
  fetch_file, to_xlsx and to_pdf scripts, alone), new helpers, and writes outside its own task folder,
  for the rest of the task, across restarts, and in its follow-ups. Marks live in `taint\`.
  Shell commands reach only allowlisted hosts; no shell names a file a tainted task wrote. A
  regex hook is not a sandbox: `containment.py` lists what it cannot stop.
- **Logs** (`logs\worker.log`, `logs\hook.log`) hold ids, statuses, counts, exit codes. Never a
  request, summary, question, progress text or path. `state.json` does keep requests and
  summaries locally (48 h) so follow-ups can carry context; it is not a log.

## Tests

```
python -m unittest discover -s tools/claude_session -p "test_*.py" -v
```

Fake engine on 127.0.0.1, fake `claude` that emits the ticket 02 event shapes and runs the real
`report.py`. Fake SMTP. About 30 s.
