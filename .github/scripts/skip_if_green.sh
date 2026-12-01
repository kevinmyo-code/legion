#!/usr/bin/env bash
# Decide whether a push to dev or main may skip its CI workflow because the SAME commit already has a
# green run of the SAME workflow (#540 item 1). A landing fast-forwards dev and main to the sha that
# integrate/ already tested, so the dev and the main push re-ran the whole suite on identical bytes.
#
# Writes `skip=true|false` to $GITHUB_OUTPUT and a plain-words reason to the step summary. The calling
# workflow's gate job runs this; its real jobs run `if: needs.gate.outputs.skip != 'true'`. A skipped
# run still ENDS `success` (its gate passed, the rest were skipped), so every reader that looks a run
# up by sha keeps working: `ci.sh green`, ship.yml's "CI green for this exact commit" (which wants a
# successful server.yml run on dev or main), the ship scripts. The verdict is the other run's, and the
# summary names it.
#
# The default is to RUN. Anything this script cannot establish turns into skip=false:
#   - not a push to $SKIP_REFS (a dispatch, a pull request and every up/integrate/ship push run in full:
#     `ci.sh run <wf> dev` is how a person forces a real run);
#   - an API error, or no other run for this sha;
#   - the NEWEST other push/dispatch run for this sha (the rule ci.sh green uses) is not completed and
#     successful: failed, cancelled and still running all mean run. A dev/main push twin that is still
#     running is ignored, because dev and main land seconds apart and each would otherwise wait on the
#     other; it is the finished integrate/ run that vouches;
#   - the push changed a file in $CACHE_FILES (build files, lockfiles, this workflow, this script). The
#     shared caches are written only by trunk runs (cache-read-only on branches), so a trunk run that
#     skipped on a dependency change would leave every later branch with a cache that misses the new
#     dependency (the #226 failure shape). Such a push runs in full and refreshes the cache.
#
# Env: GH_TOKEN, REPO, WORKFLOW (file name), SHA, RUN_ID, EVENT, REF, BEFORE (the push's before sha),
#      CACHE_FILES (ERE over repo paths), SKIP_REFS (ERE over github.ref, default dev and main).
set -uo pipefail

SKIP_REFS=${SKIP_REFS:-'^refs/heads/(dev|main)$'}
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
OUT=${GITHUB_OUTPUT:-/dev/stdout}

say() { echo "$*" | tee -a "$SUMMARY"; }
run_it() { echo "skip=false" >> "$OUT"; say "Running in full: $1"; exit 0; }

[ "$EVENT" = push ] && [[ "$REF" =~ $SKIP_REFS ]] || run_it "not a push to a trunk ref ($EVENT on $REF)."
[[ "$SHA" =~ ^[0-9a-f]{40}$ ]] || run_it "no full commit sha."

# Newest other run of this workflow for this sha, in THIS repository, push or dispatch only (a
# pull_request run reports the PR head sha but tested a merge). Same filter as ci.sh runs_for().
runs=$(gh api -X GET "repos/$REPO/actions/workflows/$WORKFLOW/runs" -f head_sha="$SHA" -f per_page=50 \
  --jq ".workflow_runs | sort_by(.created_at) | reverse | .[]
         | select(.head_sha == \"$SHA\" and .head_repository.full_name == \"$REPO\" and .id != $RUN_ID)
         | select(.event == \"push\" or .event == \"workflow_dispatch\")
         | select((.event == \"push\" and (.head_branch == \"dev\" or .head_branch == \"main\") and .status != \"completed\") | not)
         | \"\(.id) \(.status) \(.conclusion // \"-\") \(.event) \(.head_branch) \(.html_url)\"") \
  || run_it "could not read the other runs for this commit (API error)."
newest=$(printf '%s\n' "$runs" | head -n 1)
[ -n "$newest" ] || run_it "no other run of $WORKFLOW exists for this commit."
read -r rid rstatus rconc revent rbranch rurl <<<"$newest"
{ [ "$rstatus" = completed ] && [ "$rconc" = success ]; } \
  || run_it "the newest other run for this commit ($rid on $rbranch) is $rstatus/$rconc, not a success."

# The dependency/cache rule. before is the previous tip of this ref; compare lists at most 300 files
# and a truncated list proves nothing, so a long change runs in full.
if [ -z "${BEFORE:-}" ] || [[ "$BEFORE" =~ ^0+$ ]]; then run_it "no previous tip to diff against (new branch)."; fi
files=$(gh api -X GET "repos/$REPO/compare/$BEFORE...$SHA" --jq '[.files[].filename] | .[]' 2>/dev/null) \
  || run_it "could not diff $BEFORE...$SHA (API error)."
n=$(printf '%s\n' "$files" | grep -c .)
[ "$n" -lt 300 ] || run_it "the push changes 300 or more files, so its file list cannot be proved complete."
[ "$n" -gt 0 ] || run_it "the push diff is empty, which proves nothing."
hit=$(printf '%s\n' "$files" | grep -E "$CACHE_FILES" | head -n 3 | tr '\n' ' ')
[ -z "$hit" ] || run_it "the push changes dependency/cache files ($hit): trunk refreshes the shared caches."

echo "skip=true" >> "$OUT"
say "Skipped: $WORKFLOW already succeeded on this exact commit, run $rid ($revent on $rbranch), $rurl. Same sha, same bytes, same verdict."
