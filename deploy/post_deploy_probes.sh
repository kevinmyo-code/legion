#!/usr/bin/env bash
# post_deploy_probes.sh: the laptop engine ship's checks after a deploy (ship_engine_*_1121.sh steps 5
# and 6), for .github/workflows/ship.yml. Read only: GETs, requests that must be refused before any paid
# call, signed-in reads that must find each dark route off and each switched-on one answering (the
# engine brain, and the board from milestone M2), and one log read.
#
#   ENGINE_URL=... SERVICE=legion REGION=us-south1 PROJECT=... NEW_REV=<revision> SWITCHES="<names>" \
#     SWITCH_ON="<NAME=value ...>" \
#     [LEGION_ENGINE_TOKEN=<owner device token>] post_deploy_probes.sh
#
# Not carried from the laptop scripts (ship-specific, one-off): a pinned file served byte for byte (the
# garage model), an owner read of a pinned route. A ship's own dark routes come in EXTRA_PROBES.
set -euo pipefail
: "${ENGINE_URL:?}" "${SERVICE:?}" "${REGION:?}" "${PROJECT:?}" "${NEW_REV:?}"
SWITCHES=${SWITCHES:-}
SWITCH_ON=${SWITCH_ON:-}
U=${ENGINE_URL%/}
fail() { echo "::error::$1"; exit 1; }
code() { curl -sS -o /dev/null -w '%{http_code}' "$@" || echo 000; }
want() {  # want <label> <got> <allowed codes, space separated>
  case " $3 " in *" $2 "*) echo "ok $1: $2";; *) fail "$1 answered $2, not one of: $3";; esac
}
has_switch() { case " $SWITCHES " in *" $1 "*) return 0;; *) return 1;; esac; }
has_switch_on() { case " $SWITCH_ON " in *" $1="*) return 0;; *) return 1;; esac; }

echo "== health, /try and its bundle, the service worker"
curl -fsS "$U/health" >/dev/null || fail "health check failed"
echo "ok /health"
TRY_HTML=$(curl -fsS "$U/try") || fail "/try did not answer 200"
MAIN_JS=$(printf '%s' "$TRY_HTML" | grep -o 'src="/assets/index-[^"]*\.js"' | head -1 | sed 's/^src="//;s/"$//')
[ -n "$MAIN_JS" ] || fail "/try names no /assets/index-*.js script"
curl -fsS -o /dev/null -w "ok /try serves $MAIN_JS: HTTP %{http_code}, %{size_download} bytes\n" "$U$MAIN_JS" || fail "the main script did not answer 200"
SW=$(curl -fsS "$U/sw.js") || fail "/sw.js did not answer 200"
if grep -qE '\.(wasm|onnx|glb)|model-stage' <<<"$SW"; then fail "the live service worker precaches .wasm, .onnx, .glb or the 3D chunk"; fi
echo "ok service worker: no .wasm, .onnx, .glb or 3D chunk in its precache"

echo "== no-session probes (each refused before any paid call)"
J='Content-Type: application/json'
Z=00000000-0000-4000-8000-000000000000
want "POST /api/assistant/turn" "$(code -X POST -F 'text=ship check' "$U/api/assistant/turn")" "401 403"
want "POST /api/assistant/turn/cancel" "$(code -X POST -H "$J" -d "{\"turn_id\":\"$Z\"}" "$U/api/assistant/turn/cancel")" "401 403"
want "POST /api/demo/chips" "$(code -X POST -H "$J" -d '{"offer":"ship-check"}' "$U/api/demo/chips")" "401 403"
want "POST /api/assistant/robotic" "$(code -X POST -H "$J" -d "{\"conversation_id\":\"$Z\",\"turn\":0}" "$U/api/assistant/robotic")" "401 403"
want "POST /api/agents/turn" "$(code -X POST -H "$J" -d '{"transcript":"ship check"}' "$U/api/agents/turn")" "401 403 404"
want "POST /api/agents/turn/<id>/cancel" "$(code -X POST -H "$J" -d '{}' "$U/api/agents/turn/$Z/cancel")" "401 403 404"
want "POST /api/agents/turn/stream" "$(code -X POST --data-binary '' "$U/api/agents/turn/stream")" "401 403 404"
want "POST /api/agents/turn/<id>/tool_result" "$(code -X POST -H "$J" -d '{}' "$U/api/agents/turn/$Z/tool_result")" "401 403"
want "GET /api/agents/turn/<id>" "$(code "$U/api/agents/turn/$Z")" "401 403"
want "POST /api/agents/turn/<id>/go" "$(code -X POST -H "$J" -d '{}' "$U/api/agents/turn/$Z/go")" "401 403"
want "POST /api/agents/turn/<id>/take" "$(code -X POST -H "$J" -d '{}' "$U/api/agents/turn/$Z/take")" "401 403"
want "GET /api/demo/media/<x>" "$(code "$U/api/demo/media/ship-check.glb")" "401 403"
HU=$U/api/auth/head-units
# Head-unit sign-in is live on every engine (no switch since 2026-11-24), so an uncredentialled
# probe is refused by authentication, not by a 404 gate. 404 stays accepted: a detail route with a
# made-up id answers 404 once the caller is known, and these probes send no credentials.
HU_OK="401 403 404"
want "GET head-units" "$(code "$HU")" "$HU_OK"
want "POST head-units" "$(code -X POST -H "$J" -d '{"label":"ship check"}' "$HU")" "$HU_OK"
want "DELETE head-units/<id>" "$(code -X DELETE "$HU/$Z")" "$HU_OK"
want "POST head-units/revoke-all" "$(code -X POST -H "$J" -d '{}' "$HU/revoke-all")" "$HU_OK"
want "POST head-units/<id>/rotate" "$(code -X POST -H "$J" -d '{}' "$HU/$Z/rotate")" "$HU_OK"
# LEGION_BOARD switched on (ship_checks.py SWITCHED_ON, milestone M2): the board's routes are up, so with
# no credentials GET /api/board is refused by authentication. 404 here is the switched-off gate, which
# refuses before authentication (server/board/views.py): the switch did not reach the revision.
if has_switch_on LEGION_BOARD; then
  want "GET /api/board (no session, LEGION_BOARD on)" "$(code "$U/api/board")" "401 403"
fi
# EXTRA_PROBES: the ship's own dark routes, "<METHOD> <path> <codes,...>;..." (validated by
# ship_checks.py plan: an /api/ path and 4xx codes only), each sent with no credentials and an empty body.
if [ -n "${EXTRA_PROBES:-}" ]; then
  IFS=';' read -ra _probes <<<"$EXTRA_PROBES"
  for pr in "${_probes[@]}"; do
    read -r pm pp pc <<<"$pr"
    [ -n "${pm:-}" ] || continue
    want "$pm $pp (ship's dark route)" "$(code -X "$pm" --data-binary '' "$U$pp")" "${pc//,/ }"
  done
fi

if [ -n "${LEGION_ENGINE_TOKEN:-}" ]; then
  echo "== signed-in dark checks (the owner token; the routes must answer switched off)"
  A="Authorization: Token $LEGION_ENGINE_TOKEN"
  # The dark board check: unreachable while LEGION_BOARD is in SWITCHED_ON (add_checks cannot name it),
  # kept for the rollback that moves it back to SWITCHES.
  if has_switch LEGION_BOARD; then
    bc=$(code -H "$A" "$U/api/board")
    case "$bc" in
      404) echo "ok GET /api/board signed in: 404 (LEGION_BOARD off)";;
      401|403) echo "NOTE: /api/board refused the release token ($bc); dark rests on the names-only switch check";;
      *) fail "GET /api/board signed in answered $bc, not 404: the board is not dark";;
    esac
  fi
  # LEGION_BOARD switched on: the owner reads his board. A read only (server/board/views.py BoardView.get);
  # the body is card text, so it is matched and never printed. `snapshot` may be null: the laptop may not
  # have sent a board yet, and that is still the board answering.
  if has_switch_on LEGION_BOARD; then
    B=$(mktemp)
    c=$(curl -sS -o "$B" -w '%{http_code}' -H "$A" "$U/api/board" || echo 000)
    if grep -qF 'LEGION_BOARD is not on' "$B"; then rm -f "$B"; fail "GET /api/board as the owner says LEGION_BOARD is not on, after the ship switched it on"; fi
    case "$c" in
      200) grep -qE '"spoken": *\[' "$B" || { rm -f "$B"; fail "GET /api/board as the owner answered 200 without the board's shape (no spoken lines)"; }
           echo "ok GET /api/board as the owner: 200 (LEGION_BOARD on)";;
      401|403) echo "NOTE: /api/board refused the release token ($c); the on-switch rests on the no-session probe and the revision's env check";;
      *) rm -f "$B"; fail "GET /api/board as the owner answered $c, not 200";;
    esac
    rm -f "$B"
  fi
  # The agents door's dark check lived here while LEGION_AGENTS_TURN was a dark switch; it is switched
  # ON by the ship now (ship_checks.py SWITCHED_ON) and `add_checks` cannot name it as dark again.
  # LEGION_AGENTS_TURN is switched ON by the ship (ship_checks.py SWITCHED_ON), so with the owner token
  # the engine must say it answers turns, and the turn read of a made-up id must not say it is off.
  # Reads only: no turn runs, nothing is spent.
  if has_switch_on LEGION_AGENTS_TURN; then
    B=$(mktemp)
    c=$(curl -sS -o "$B" -w '%{http_code}' -H "$A" "$U/api/agents/brain" || echo 000)
    case "$c" in
      200) grep -qE '"engine_answering": *true' "$B" || fail "GET /api/agents/brain as the owner: engine_answering is not true although the ship switched LEGION_AGENTS_TURN on"
           echo "ok GET /api/agents/brain as the owner: engine_answering true";;
      401|403) echo "NOTE: /api/agents/brain refused the release token ($c); the on-switch rests on the revision's env check";;
      *) fail "GET /api/agents/brain as the owner answered $c, not 200";;
    esac
    c=$(curl -sS -o "$B" -w '%{http_code}' -H "$A" "$U/api/agents/turn/$Z" || echo 000)
    if grep -qF 'LEGION_AGENTS_TURN is not on' "$B"; then fail "GET /api/agents/turn/<id> as the owner says LEGION_AGENTS_TURN is not on, after the ship switched it on"; fi
    case "$c" in
      404|401|403) echo "ok GET /api/agents/turn/<id> as the owner: $c, not the switched-off words";;
      *) fail "GET /api/agents/turn/<id> as the owner answered $c, not 404 for a made-up id";;
    esac
    rm -f "$B"
  fi
else
  echo "NOTE: no owner token in this job: the signed-in dark checks did not run"
fi

echo "== error-level log lines on $NEW_REV"
sleep 60
ERRS=$(gcloud logging read "resource.type=\"cloud_run_revision\" AND resource.labels.service_name=\"$SERVICE\" AND resource.labels.revision_name=\"$NEW_REV\" AND severity>=ERROR" \
  --project "$PROJECT" --format='value(timestamp)' --freshness=1h) || fail "could not read the revision's log"
N=$(printf '%s\n' "$ERRS" | grep -c . || true)
[ "$N" = 0 ] || fail "$NEW_REV has $N error-level log lines since it started; read them (rollback text above) before going on"
echo "ok log: 0 error-level lines on $NEW_REV"
echo "post-deploy probes: all passed"
