# Setting up the off-cloud backup on AWS

The decision is [ADR 0106](adr/0106-off-cloud-backup-copy-on-aws.md), and the code is `deploy/aws/`. To restore, see [aws-backup-restore.md](aws-backup-restore.md).

**This is optional.** LEGION runs the same without it. Each step says what it is for and what it teaches. The whole thing fits in one or two sittings of about two hours, most of it waiting on email and sign-in pages. **Spending:** under $0.01 a month at today's dump size (the ADR has the arithmetic), with a budget alert at $1.

Run the commands in Git Bash from the repository root. Where a command shows `<like-this>`, put in your own value. Commit none of those values: account numbers, emails and key files never go in the repository.

**Two steps need the owner's ruling before they are done**, because they change the engine rather than add to AWS: step 10 (a new package in the engine image) and step 11 (more memory for the worker job). Until both are done, leave step 12 alone: the engine's copy stays off and nothing changes.

## 0. Tools (once per machine)

```
winget install Hashicorp.Terraform Amazon.AWSCLI FiloSottile.age
```

PostgreSQL 17's binaries are needed for the restore drill only (step 14). Set `LEGION_PG_BIN_DIR` to their `bin` folder when they are not on PATH.

## 1. Create the AWS account

Sign up at aws.amazon.com with an email address only you read. The account's first login is the **root user**.

*Why:* the root user can do anything, including close the account, so it gets locked down in step 2 and then never used day to day.
*Teaches:* the account as the boundary of everything, and billing.

## 2. Protect the root user

In the console as root, open **Security credentials** and assign an **MFA device** (a passkey or an authenticator app). **Create no access keys for root.** Then open **Account**, find "IAM user and role access to Billing information", and turn it on. Step 3's user can then see the bill.

*Why:* nearly every account takeover starts with a root password and no MFA.
*Teaches:* root versus everything else.

## 3. Make your everyday sign-in: IAM Identity Center

In the console, open **IAM Identity Center** and choose **Enable**, in region `us-east-2`. Then:

1. **Users, Add user:** your name and email. Accept the invite and set up MFA when asked.
2. **Permission sets, Create:** predefined `AdministratorAccess`. Set its session length to 4 hours.
3. **AWS accounts:** select your account, then **Assign users**: your user with that permission set.
4. Point the CLI at it. When asked, give the "AWS access portal URL" from the Identity Center dashboard, region `us-east-2`, and profile name `legion-admin`:
   ```
   aws configure sso
   aws sts get-caller-identity --profile legion-admin
   ```

*Why:* this signs you in with short-lived credentials that expire on their own, so no access key sits in a file. **Every apply runs with this login, from this laptop.** GitHub can only plan.
*Teaches:* how humans get into AWS without long-lived keys, the same idea the engine uses in step 12.

From here on, `export AWS_PROFILE=legion-admin` in each new shell, and `aws sso login` when it says the session expired.

## 4. Make the household's backup key, outside the repository

```
age-keygen -o "$HOME/legion-backup.agekey"
```

It is written to your home folder, never inside the repository (`*.agekey` is in `.gitignore` as a second guard). It prints `Public key: age1...`. Keep that line; it is not a secret. **The file is the secret.**

Make two offline copies, then delete the file from the laptop:

1. **A USB stick kept at home**, holding only this file. The restore drill reads the key from it (`--identity <USB path>/legion-backup.agekey`).
2. **A paper copy kept somewhere else**, such as with your passport or at a relative's: open the file, and write or print the line that starts `AGE-SECRET-KEY-1`. That one line is the whole key.

```
rm "$HOME/legion-backup.agekey"
```

A password manager is allowed as a third place, if you want one. It is a place: whoever runs it, plus your master password, then stands between the key and every copy. Do not use a Google account's password manager for it, so the key and the Drive copy never share one login. The ADR says the same.

*Why:* the engine encrypts every copy to this key before it leaves Google, so neither Google nor AWS can read the copies. **Lose both offline copies of this file and every S3 backup is unreadable.**
*Teaches:* client-side encryption: the cloud stores bytes it cannot open.

## 5. Make the bucket Terraform keeps its state in

Terraform cannot create the bucket it stores its own state in, so this one is made by hand:

```
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
STATE=legion-tfstate-$ACCOUNT
aws s3api create-bucket --bucket "$STATE" --region us-east-2 --create-bucket-configuration LocationConstraint=us-east-2
aws s3api put-bucket-versioning --bucket "$STATE" --versioning-configuration Status=Enabled
aws s3api put-public-access-block --bucket "$STATE" --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
echo "$STATE"
```

*Why:* state is Terraform's record of what it built. Versioning lets you undo a bad write to it, and S3-native locking (`use_lockfile`) stops two applies from colliding.
*Teaches:* S3 basics, and the bootstrap problem every infrastructure-as-code setup has.

## 6. Give the worker job its own Google identity (required before step 7)

Today the worker job (`legion-worker`, every scheduled task including the backup) and the web service both run as the project's **default compute service account**. AWS must trust an identity that only the worker job holds, or the web service could write backups too. So the worker job moves to a dedicated account first. **Do this before the first apply, and never give Terraform the default compute account's id.**

These are Google writes, run by you, by hand:

```
PROJECT=<project-id>
REGION=us-south1
WORKER=legion-worker@$PROJECT.iam.gserviceaccount.com
COMPUTE=$(gcloud projects describe "$PROJECT" --format='value(projectNumber)')-compute@developer.gserviceaccount.com

# Look first (read-only): what the job runs as now, and the compute account's project roles.
gcloud run jobs describe legion-worker --region "$REGION" --project "$PROJECT" \
  --format='value(spec.template.spec.template.spec.serviceAccountName)'
gcloud projects get-iam-policy "$PROJECT" --flatten=bindings \
  --filter="bindings.members:serviceAccount:$COMPUTE" --format='value(bindings.role)'

# The account.
gcloud iam service-accounts create legion-worker --project "$PROJECT" \
  --display-name "LEGION worker job (ADR 0106)"

# Read access to every secret the job mounts today.
for s in $(gcloud run jobs describe legion-worker --region "$REGION" --project "$PROJECT" --format=json \
  | python -c "import json,sys; c=json.load(sys.stdin)['spec']['template']['spec']['template']['spec']['containers'][0]; print(' '.join(sorted({e['valueFrom']['secretKeyRef']['name'] for e in c.get('env', []) if 'valueFrom' in e})))"); do
  gcloud secrets add-iam-policy-binding "$s" --project "$PROJECT" \
    --member "serviceAccount:$WORKER" --role roles/secretmanager.secretAccessor
done

# claude_files_prune deletes from the Claude files bucket, when one is set in deploy/cloudrun/.env.
gcloud storage buckets add-iam-policy-binding "gs://<LEGION_CLAUDE_FILES_BUCKET value>" \
  --member "serviceAccount:$WORKER" --role roles/storage.objectAdmin

# The GitHub ship identity may deploy the job as this account (it already may as the compute one).
gcloud iam service-accounts add-iam-policy-binding "$WORKER" --project "$PROJECT" \
  --member "serviceAccount:legion-ship@$PROJECT.iam.gserviceaccount.com" --role roles/iam.serviceAccountUser

# Move the job, prove its secrets are readable with a task that touches no data, read the id.
gcloud run jobs update legion-worker --region "$REGION" --project "$PROJECT" --service-account "$WORKER"
gcloud run jobs execute legion-worker --region "$REGION" --project "$PROJECT" --args=manage.py,check --wait
gcloud iam service-accounts describe "$WORKER" --project "$PROJECT" --format='value(uniqueId)'
```

The last line prints the numeric **uniqueId**: step 7's `google_service_account_unique_id`, and step 9's `GCP_BACKUP_SA_UNIQUE_ID` secret. Keep it until step 9; it names the identity AWS will trust, so keep it out of anything public.

What the job needs was traced from the repository (`deploy/crontab` and the code each task runs), not proven. If a task's log later shows a permission error, grant that one role to `legion-worker`, never to the compute account. Three things to keep in mind:

- **From now on, every new secret is granted to both accounts.** `deploy/cloudrun/README.md` grants each secret to the compute account only, and the ship's "secret is readable" check (`deploy/ship.py`) looks at the web service's account only. A secret the worker job mounts but cannot read stops the job from starting, and with it every scheduled task, the Drive backup included. Run the same `gcloud secrets add-iam-policy-binding` line a second time with `--member "serviceAccount:$WORKER"`.

- **The separation is real only if the web service cannot act as the worker account.** If the second read command lists `roles/editor`, `roles/owner`, `roles/iam.serviceAccountUser` or `roles/iam.serviceAccountTokenCreator` for the compute account, the web service could still start a job as `legion-worker`. Removing that grant is a separate change to the web service, and the owner's ruling.
- **A later ship keeps the account: traced in the gcloud source, not yet observed.** No ship script passes `--service-account`, and gcloud 583 changes a job's account only when that flag is given (`googlecloudsdk/command_lib/run/flags.py`, the `ServiceAccountChanges` line). After the next ship, run the first read command again. If it shows the compute account, the copy fails closed: STS refuses the role, the backup line says `NOT sent`, and the alarm fires within days. Run `gcloud run jobs update ... --service-account` again.

*Why:* AWS trusts exactly one Google identity. It should be one only the backup's job holds.
*Teaches:* service accounts as workload identities, and why the default one is shared by everything.

## 7. First apply, from your laptop

Every value is set again here, so this works in a new shell:

```
export AWS_PROFILE=legion-admin
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
STATE=legion-tfstate-$ACCOUNT
REPO_ID=$(gh api repos/<owner>/<repo> --jq .id)
cd deploy/aws
terraform init \
  -backend-config="bucket=$STATE" -backend-config="key=legion/aws-backup.tfstate" \
  -backend-config="region=us-east-2" -backend-config="use_lockfile=true"
terraform apply \
  -var="state_bucket=$STATE" \
  -var="google_service_account_unique_id=<uniqueId from step 6>" \
  -var="github_repository=<owner>/<repo>" \
  -var="github_repository_id=$REPO_ID" \
  -var="alert_email=<your email>"
```

Read the plan before typing `yes`: about 27 resources, nothing destroyed. It includes an **account-wide S3 public access block**: no bucket in this account can ever be made public, not only the backup bucket. Then commit the `.terraform.lock.hcl` that `init` wrote, in a normal commit. Afterwards `terraform output` prints the engine settings for step 12.

**Every later change applies the same way**, from this laptop with the step 3 login. GitHub has no role that can apply.

*Teaches:* IAM roles, trust policies, a permissions boundary, a bucket policy, Lambda, EventBridge Scheduler, CloudWatch, SNS and Budgets, all in one plan you can read.

## 8. Confirm the alarm email

AWS sends "AWS Notification - Subscription Confirmation" to the alert address. Click its link. Until you do, the missing-backup alarm has nowhere to go. Budget emails need no confirmation.

## 9. Let GitHub plan

From the repository root, in any shell:

```
export AWS_PROFILE=legion-admin
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
printf '%s' "$ACCOUNT" | gh secret set AWS_ACCOUNT_ID
printf '%s' "legion-tfstate-$ACCOUNT" | gh secret set AWS_STATE_BUCKET
gh secret set GCP_BACKUP_SA_UNIQUE_ID    # paste step 6's uniqueId when asked
gh secret set AWS_ALERT_EMAIL            # paste your email when asked
gh variable set AWS_REGION --body us-east-2
```

**Four repository secrets and one variable.** None of the four is a credential. They are secrets because this repository is public, so its Actions logs are too: GitHub prints a step's settings in the log and hides only secrets there. The account id, the state bucket (its name carries the account id), the service account id and your email each name something of yours. The region names nothing, so it stays a variable. Never set any of the four as a variable: a variable is printed in the log. The workflow checks only whether each one is set. From now on, a pull request that touches `deploy/aws/` gets a read-only plan, and **Actions, AWS backup slice, Run workflow** on `dev` runs one by hand.

The plan role trusts this repository's numeric id and `.github/workflows/aws.yml` only. If the plan job is refused its role ("Not authorized to perform sts:AssumeRoleWithWebIdentity"), the `job_workflow_ref` condition in `deploy/aws/iam_deploy.tf` is the first thing to check: GitHub documents that claim for reusable workflows, and nobody has yet seen the token this workflow gets.

*Teaches:* OIDC federation from GitHub. The workflow proves which repository and file it is, and AWS hands it a read-only role for an hour.

## 10. Add age to the engine image and ship by hand (needs the owner's ruling)

**A new package in the engine image is a ruling, not a setup step.** Until it is made, the engine has no `age`, and with the copy switched on the backup line says `Off-cloud copy: NOT sent ... age is not installed in the engine image` and sends nothing.

When ruled, change this line of `server/Dockerfile`:

```
    && apt-get install -y --no-install-recommends curl "postgresql-client-${PG_MAJOR}" \
```

to:

```
    && apt-get install -y --no-install-recommends curl "postgresql-client-${PG_MAJOR}" age \
```

with a comment above it naming ADR 0106. Commit it on its own. **Ship it from the laptop with `deploy/ship.py`:** the GitHub ship path refuses any change to `server/Dockerfile` (`deploy/ship_checks.py`, `FROZEN`). Do not run `deploy/cloudrun/deploy.py` and `deploy_job.py` by hand for this: gcloud's `--env-vars-file` removes every live env setting before it adds the file's (gcloud 583, `command_lib/run/flags.py`), so they drop silently every live setting the laptop's `.env` lacks. Debian trixie ships `age` for amd64 and arm64; no CI builds the image, so this ship is its first build.

`ship.py` builds from the deploy tree `../legion-deploy` and takes the env from that tree's `deploy/cloudrun/.env`, with `deploy/cloudrun/flags.yaml` over it. With the command below it stops: between :30 and :45 (the :40 cron); when `origin/dev` or `origin/main` is not an ancestor of the commit (not a fast-forward); on a real local change in the deploy tree; when the worker checkout has local changes, or a Claude worker task is running and the worker must move to the commit; on a flag `.env` and `flags.yaml` disagree about; and on any live env name it would drop. A `dev` that moves on after you read it stops it too: `origin/dev` is then no longer an ancestor of the commit (`deploy/ship.py`, the fast-forward check). `--expect-dev` and `--branch` pin `dev` more tightly; the command below passes neither. **It checks env names, not values:** a stale value in `.env` ships as it is. So:

**1. Compare the laptop's `.env` with the live engine,** plain settings only. GitHub ships have set the live env from the `CLOUDRUN_ENV` secret since 2026-11-21, so the laptop's `.env` may be behind. From the repository root at `origin/dev`, signed in to gcloud, with step 6's two variables set again:

```
PROJECT=<project-id>
REGION=us-south1
ENVF=../legion-deploy/deploy/cloudrun/.env
T=$(mktemp -d)
gcloud run services describe legion --project "$PROJECT" --region "$REGION" --format=json > "$T/service.json"
gcloud run jobs describe legion-worker --project "$PROJECT" --region "$REGION" --format=json > "$T/job.json"
python - "$ENVF" "$T/service.json" "$T/job.json" <<'EOF'
import json, sys
from pathlib import Path
sys.path[:0] = ["deploy", "deploy/cloudrun"]
import _common as c
import ship
env_file, svc_file, job_file = sys.argv[1:]
try:
    values = ship.decide_flags(
        ship.read_env_text(Path(env_file).read_text(encoding="utf-8")),
        ship.load_flags(Path("deploy/cloudrun/flags.yaml").read_text(encoding="utf-8")),
        lambda secret: True,
    ).values
except ship.Stop as stop:
    sys.exit(f"stop: {stop}")
plans = {"service": c.plain_env_from(values), "job": c.job_plain_env_from(values)}
for side, path in (("service", svc_file), ("job", job_file)):
    spec = json.loads(Path(path).read_text(encoding="utf-8"))["spec"]["template"]["spec"]
    cont = (spec if side == "service" else spec["template"]["spec"])["containers"][0]
    live = {e["name"]: e["value"] for e in cont.get("env", []) if "value" in e and "valueFrom" not in e}
    plan = plans[side]
    differs = sorted(n for n in live.keys() & plan.keys() if live[n] != plan[n])
    print(f"{side}, value differs: {' '.join(differs) or 'none'}")
    print(f"{side}, live, a ship would drop: {' '.join(sorted(live.keys() - plan.keys())) or 'none'}")
    print(f"{side}, a ship would add: {' '.join(sorted(plan.keys() - live.keys())) or 'none'}")
EOF
rm -rf "$T"
```

It builds the plain env a ship would send, the way `ship.py` does (`.env`, then `flags.yaml`, then `deploy/cloudrun/_common.py`), and compares it with the live service's and job's plain settings. It prints names only, with one exception: when `.env` and `flags.yaml` disagree about a flag, its `stop:` line shows both values of that flag. A flag value is a switch such as `on`, or the GitHub repository list (`deploy/cloudrun/flags.yaml`), never a secret. Secrets are left out on both sides. It counts every flag's secret as readable; the dry run checks that. On a difference:

- **value differs:** the live value is what runs, and the ship would replace it with `.env`'s. Unless you mean to change that setting (a change with its own ruling), copy the live value into `.env`: Cloud Run's console shows it on the service's or job's "Variables & Secrets" tab. A name that `flags.yaml` sets takes its value from there, not `.env`: a difference on one means the live value is not the committed one, so stop and find out why.
- **live, a ship would drop:** the dry run stops on it too. Add the name to `.env` with its live value.
- **a ship would add:** a name `.env` sets that is not live. Expect none here; find out why before the real run.

Run it again until the first two lines of each side say `none`.

**2. Dry run.** It reads the live engine and changes nothing:

```
git fetch origin
python deploy/ship.py --sha $(git rev-parse origin/dev) --deploy-tree ../legion-deploy \
    --worker-tree ../legion-claude-on --dry-run
```

Read its `env:` line: it should say `adds: nothing`. If it stops with "the deploy would drop live service env" (or job env), a setting a GitHub ship turned on is missing from the laptop's `.env`: add each name it lists with its value from `deploy/ship_checks.py` `SWITCHED_ON`, or for `LEGION_BOOTSTRAP_HOUSEHOLD_ID` the live job's value, and run it again.

**3. The same command without `--dry-run`** ships it.

## 11. Give the worker job room for the encrypted copy (the owner's call: a cost change)

The job's `/tmp` is in memory. While `age` runs, the plain dump and its encrypted copy are both there, so the backup needs about **twice the dump size plus the process**: about 112 MB of files at the December 2026 size (56 MB), and the Django process on top, against the job's 512 MiB. The S3 step deletes the plain dump once it is sealed, which shortens the time both are held but not the peak.

To give it room, change one line of `deploy/cloudrun/deploy_job.py`:

```
        "--memory", "512Mi",
```

to:

```
        "--memory", "1Gi",
```

and ship it. Every worker task then runs with 1 GiB, which doubles the job's memory charge per second of run time (still inside Cloud Run's free allowance at today's use, unchecked). A `gcloud run jobs update --memory` alone would be undone by the next ship, because `deploy_job.py` sets the memory on every deploy.

If the dump grows past about 250 MB, check this again: the S3 step is the only part of the backup that needs the second copy.

## 12. Switch the engine's copy on

Only after steps 10 and 11 are live. Before step 10 the engine has no `age` and sends nothing; before step 11 the job may run out of memory.

Run the gcloud blocks of this step in one Git Bash shell, from the repository root (sub-step 5 runs in Cloud Shell, as it says). In a new shell, set step 6's two variables again first. Every gcloud line below names them:

```
PROJECT=<project-id>
REGION=us-south1
```

The four settings go straight onto the live job and service, then into the two files a ship reads them from. Not through a ship, because:

- **A ship of a commit the engine already runs changes nothing.** `ship.py --force` finds the image built and the job and the service on that digest, and skips all three, so new `.env` lines never reach Cloud Run.
- **The GitHub ship refuses to add an env name** the live service or job does not carry (`deploy/ship_engine_deploy.sh`; only the switches committed in `deploy/ship_checks.py` may be added).
- **Both ships stop on a live env name their env lacks** ("the deploy would drop live env"). So once the four are live, the laptop's `.env` and the `CLOUDRUN_ENV` secret must both name them. Until they do, any ship stops before it changes anything.

**1. The four values.** The first three come from Terraform; the fourth is step 4's public key:

```
export AWS_PROFILE=legion-admin
VARS="$(terraform -chdir=deploy/aws output -json engine_env \
  | python -c "import json,sys; print(','.join(k + '=' + v for k, v in sorted(json.load(sys.stdin).items())))"),LEGION_BACKUP_AGE_RECIPIENT=<age1... from step 4>"
```

**2. Check that the engine serves shipped code, then set them on the job and the service.** No ship may be running. First note how many env names each carries now: sub-step 3 below, its two commands with `wc -l` in place of `grep '^LEGION_BACKUP_'`. Then the check. It reads the live engine, changes nothing, and ends with `PASS` or `STOP` in words:

```
unset DIGEST
T=$(mktemp -d)
gcloud run services describe legion --project "$PROJECT" --region "$REGION" --format=json > "$T/service.json"
gcloud run jobs describe legion-worker --project "$PROJECT" --region "$REGION" --format=json > "$T/job.json"
REV=$(python -c "import json,sys; print(json.load(open(sys.argv[1]))['status'].get('latestReadyRevisionName', ''))" "$T/service.json" 2>/dev/null)
gcloud run revisions describe "${REV:-none}" --project "$PROJECT" --region "$REGION" --format=json > "$T/revision.json"
python - "$T" <<'EOF'
import json, sys
from pathlib import Path
d = Path(sys.argv[1])
def load(name):
    try:
        return json.loads((d / f"{name}.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
def get(obj, *path):
    for key in path:
        try:
            obj = obj[key]
        except (KeyError, IndexError, TypeError):
            return ""
    return obj or ""
svc, job, rev = load("service"), load("job"), load("revision")
ready = get(svc, "status", "latestReadyRevisionName")
created = get(svc, "status", "latestCreatedRevisionName")
digest = get(rev, "status", "imageDigest")
template = get(svc, "spec", "template", "spec", "containers", 0, "image")
job_image = get(job, "spec", "template", "spec", "template", "spec", "containers", 0, "image")
routes = get(svc, "spec", "traffic") or []
served = [(t.get("revisionName"), t.get("percent")) for t in get(svc, "status", "traffic") or [] if t.get("percent")]
stops = []
if not ready or not created:
    stops.append("could not read the service's newest and ready revisions")
elif created != ready:
    stops.append(f"the newest revision ({created}) is not the ready one ({ready}): "
                 "a deploy failed or is still running, and the service's template holds its settings")
if not (len(routes) == 1 and routes[0].get("latestRevision") is True and routes[0].get("percent") == 100):
    stops.append("traffic does not follow the newest revision (a rollback or a split pins it by name), "
                 "so the update would make a revision that is not the one serving")
if served != [(ready, 100)]:
    stops.append(f"{ready or 'the ready revision'} does not serve 100% of the traffic (serving: {served or 'unread'})")
if "@sha256:" not in digest:
    stops.append(f"could not read the image digest {ready or 'the ready revision'} runs")
elif job_image != digest:
    stops.append(f"the job runs {job_image or 'an unread image'}, not the serving {digest}")
if "@sha256:" in template and template != digest:
    stops.append(f"the service's template names {template}, not the serving {digest}")
if stops:
    for line in stops:
        print(f"STOP: {line}.")
    print("STOP: nothing changed. Do not set the four.")
else:
    (d / "digest").write_text(digest, encoding="utf-8")
    print(f"{ready} is the newest revision and serves 100% of the traffic; it runs {digest}, and so does the job.")
    if template != digest:
        print(f"The template names {template}; the update below names the digest instead.")
    print("PASS")
EOF
DIGEST=$(cat "$T/digest" 2>/dev/null); rm -rf "$T"
```

Go on only after `PASS`, and run the next block straight after it: a ship in between leaves the digest stale, so after any ship run the check again. The next block refuses to run without a `PASS` in this shell. `STOP` names what is wrong. Change nothing, then:

- **A deploy that failed or is still running** left its settings in the service's template, and an update would start a revision from them. Let a running ship finish, or ship the code you mean to run (step 10's laptop ship, or a GitHub ship) until it ends with a new revision at 100% of the traffic. Then check again.
- **Traffic pinned to a revision by name** (a rollback does that): the update would make a revision that gets no traffic, and no ship undoes the pin, because gcloud routes a new revision only when traffic follows the latest (`has_latest` in `surface/run/deploy.py` and `surface/run/services/update.py`). Moving the traffic back is your decision, outside this guide.
- **The job on another image than the service:** the last ship did not finish, or the job was changed by hand. Ship again as in the first case.

Then:

```
if [ -n "${DIGEST:-}" ]; then
  gcloud run jobs update legion-worker --project "$PROJECT" --region "$REGION" --update-env-vars "$VARS" \
    && gcloud run services update legion --project "$PROJECT" --region "$REGION" \
         --image "$DIGEST" --update-env-vars "$VARS"
else
  echo "STOP: nothing changed. Run the check above until it prints PASS."
fi
```

`--update-env-vars` adds or replaces only the names it is given. Every other env setting, every secret mount, the memory, the labels and the job's service account stay as they are: gcloud 583 clears the other env settings only for `--set-env-vars`, `--env-vars-file` or `--clear-env-vars` (`command_lib/run/flags.py`, `_GetEnvChanges`), and changes labels only for a label flag. That is traced in the gcloud source, not yet observed.

**The service's `--image` names the digest the serving revision runs,** so the new revision runs that image. Without it, the new revision takes its image from the template, and the template may name `server:latest`: every GitHub ship deploys that tag (`deploy/cloudrun/deploy.py`), and a later build can move it to code no ship finished. Cloud Run's deploying page says a tag "will be resolved to a digest" for a revision; it does not say whether a later revision keeps the earlier digest, and naming the digest makes that question moot. The image is all the digest fixes. The rest of the template is the serving revision's only because the check found the newest revision serving, which is why the check comes first. The job's image is not named: both ships set it by digest (`deploy/ship_engine_deploy.sh`, `deploy/ship.py`), and the check found it equal to the serving one.

The job's change reaches its next execution. The service's makes a new revision of the serving image with the four names added, and gcloud sends it all the traffic because traffic follows the newest revision (`surface/run/services/update.py`, `has_latest`; the check proved that). A digest in the template changes no later ship: the GitHub ship names `server:latest` again and the laptop ship a digest, and neither reads the template's image (each reads the serving revision's). Only `backup_nightly` reads the four; the service carries them unread, as every ship lays them out (`deploy/cloudrun/_common.py`).

**3. Confirm the four names are live.** These print env names only, never a value:

```
gcloud run services describe legion --project "$PROJECT" --region "$REGION" \
  --format='value(spec.template.spec.containers[0].env[].name)' | tr ' ;,' '\n' | grep '^LEGION_BACKUP_'
gcloud run jobs describe legion-worker --project "$PROJECT" --region "$REGION" \
  --format='value(spec.template.spec.template.spec.containers[0].env[].name)' | tr ' ;,' '\n' | grep '^LEGION_BACKUP_'
```

Each prints the four names. Run them again with `wc -l` in place of `grep '^LEGION_BACKUP_'`: each count is four higher than the one you noted before sub-step 2, so nothing else went. Then run step 6's first read command again (it uses the `PROJECT` and `REGION` set at the top of this step): it still shows `legion-worker`.

**4. Add the same four lines to the laptop's `.env`** (`../legion-deploy/deploy/cloudrun/.env`), so the next `ship.py` run keeps them:

```
LEGION_BACKUP_S3_BUCKET=<bucket>
LEGION_BACKUP_S3_REGION=us-east-2
LEGION_BACKUP_S3_ROLE_ARN=<writer role ARN>
LEGION_BACKUP_AGE_RECIPIENT=age1...
```

Step 10's comparison then names none of the four.

**5. Put the four names where the GitHub ship reads them.** `CLOUDRUN_ENV` is a secret of the `production` environment and is replaced whole, never edited. The repository's tool rebuilds it from the live service's and job's own plain settings, which now carry the four. It never reads or prints a secret's value:

```
bash deploy/cloudrun/github_setup.sh --github
```

Run it in Google Cloud Shell (shell.cloud.google.com), as its header says, from a clone of the repository. It needs gcloud signed in, `python3` and `gh`; `command -v gcloud python3 gh` must print three paths. Google's Cloud Shell page lists Python 3 and does not list `gh`, so install `gh` there if it is missing. Not in this laptop's Git Bash: it has no `python3` command, so the script dies at its first `python3` line, after re-applying its Google grants (steps 1 to 4, which already exist) and before anything on GitHub.

It rewrites more than the secret. On GitHub, in the `production` environment:

- **the environment's protection,** by a PUT that names one required reviewer, the `gh` login running it, and custom deployment branches. A reviewer added by hand is gone afterwards;
- **a `dev` branch policy,** added only when missing;
- **the variables** `GCP_PROJECT`, `GCP_WIF_PROVIDER`, `GCP_SHIP_SERVICE_ACCOUNT`, `LEGION_ENGINE_URL` and `LEGION_APK_BUCKET`, from the live values;
- **the `CLOUDRUN_ENV` secret.**

On Google it re-applies the ship identity's roles and bindings. Afterwards, in the repository's Settings, Environments, `production`, check: the required reviewer is you, deployment branches list `dev`, `CLOUDRUN_ENV` was updated today, and any other protection setting you had set by hand is still there.

**6. The next GitHub ship.** Run it with `dry_run` on first (its default): it stops after its read-only checks, and it stops on a live name the rebuilt secret lacks. Its `expect_live_rev` is the revision sub-step 2's service update made. Its `live_code` is the commit that revision's code was built from (sub-step 2 changed settings, not code). Read it from the revision's labels; do not assume it is step 10's or 11's commit, because any GitHub ship since then moved it:

```
REV=$(gcloud run services describe legion --project "$PROJECT" --region "$REGION" --format='value(status.latestReadyRevisionName)')
gcloud run revisions describe "$REV" --project "$PROJECT" --region "$REGION" --format=json \
  | python -c "import json,sys; l=json.load(sys.stdin)['metadata'].get('labels') or {}; print('expect_live_rev', sys.argv[1]); print('legion-commit', l.get('legion-commit') or 'none'); print('legion-sha', l.get('legion-sha') or 'none')" "$REV"
```

Sub-step 2 changed no label, so the revision carries the labels the deploy before it left. If `legion-commit` names a commit, a GitHub ship set it: that is `live_code`, and the ship stops if they differ. If it says `none`, the last deploy was not a GitHub ship. Then `legion-sha` is the commit the laptop's `ship.py` last set, right only if that was the last deploy (a GitHub ship leaves the label as it was), so check it against that run's output before you use it. The GitHub ship's first step then prints that `live_code` "rests on the pin": nothing on the engine checks it.

## 13. First copy

The simplest way is to wait for the 1st, when the monthly job runs on its own. To see it now, run the job once by hand:

```
gcloud run jobs execute legion-worker --region us-south1 --args=manage.py,backup_nightly --wait
```

**A run by hand is a whole backup, with costs.** It pulls a full dump out of Supabase, about 120 MB on the wire, against the monthly egress cap the backup went monthly to save. It also adds a day folder on Drive, and Drive's retention then trashes the oldest of its twelve. Do it once, not as a habit. In the job's log, the backup line now ends with `Off-cloud copy: s3://.../legion/<date>/legion-<date>-<random>.dump.age, N bytes, age-encrypted.` If it says `NOT sent`, the rest of the line says why: an STS refusal means steps 6 and 7 disagree about the uniqueId, or the job is not running as `legion-worker`. `NOT CONFIRMED` means the copy may have landed: either the whole file went out and S3 never answered, or S3 failed once and then found the key taken. The check below says.

Then check it from the AWS side without waiting a day:

```
aws lambda invoke --function-name legion-backup-check --cli-binary-format raw-in-base64-out --payload '{}' /dev/stdout
```

It answers `"ok": true`.

## 14. First restore

Follow [aws-backup-restore.md](aws-backup-restore.md). Until a restore has passed, this is not a backup.

## First apply: prove these

Nothing here has run against a real account. Each item below is a claim the code and these steps make that only a real run can settle. Tick them in order; an item that fails is a stop, not a note. The list is the blind reviewer's (round 2, 2026-12-05), reworded.

1. **The public log shows nothing of yours.** After step 9, dispatch a plan on `dev` (Actions, AWS backup slice, Run workflow) and read the whole log of both jobs. The account id, the state bucket, the service account id and your email appear only as `***` or `(sensitive value)`. If any shows in clear, delete that run's logs (the run's page, the menu, "Delete all logs") and stop.
2. **The worker job runs on its new identity.** After step 6's `jobs update --service-account`, wait for the next half-hourly `heartbeat` run (`deploy/crontab`) and see it succeed in the job's executions. That proves Cloud Scheduler can still start it and every secret it mounts is readable. To undo: `gcloud run jobs update legion-worker --region us-south1 --service-account <the compute account>`. Check again that the compute account holds no Editor, Owner, Service Account User or Token Creator role (step 6's second read command).
3. **The first apply succeeds.** If IAM refuses the plan role's trust for lacking a `sub` condition, add a `StringLike` condition on `token.actions.githubusercontent.com:sub` in `deploy/aws/iam_deploy.tf`.
4. **GitHub gets its plan role.** The dispatched plan in item 1 assumes `legion-backup-plan`. If it is refused, the `job_workflow_ref` condition in `deploy/aws/iam_deploy.tf` is the first suspect (step 9).
5. **AWS trusts the worker's Google identity.** The first real backup (step 13) gets STS credentials. That proves the trust policy's `aud`/`azp`, `sub` and `oaud` checks with a real Google token.
6. **The bucket policy refuses what it should.** Try each with your admin login, from the repository root. Each request breaks one rule and meets every other (HTTPS, a key under `legion/`, `If-None-Match`, storage class `STANDARD`, a checksum, which an Object Lock bucket requires), so its 403 (AccessDenied) proves that one rule:

   ```
   export AWS_PROFILE=legion-admin
   BUCKET=$(terraform -chdir=deploy/aws output -json engine_env \
     | python -c "import json,sys; print(json.load(sys.stdin)['LEGION_BACKUP_S3_BUCKET'])")
   printf 'refusal test\n' > refusal-test.txt
   # No If-None-Match:
   aws s3api put-object --bucket "$BUCKET" --key legion/refusal-test/1.txt --body refusal-test.txt \
     --storage-class STANDARD --checksum-algorithm CRC32
   # Storage class GLACIER_IR:
   aws s3api put-object --bucket "$BUCKET" --key legion/refusal-test/2.txt --body refusal-test.txt \
     --if-none-match '*' --storage-class GLACIER_IR --checksum-algorithm CRC32
   # No storage-class header (refused on purpose: the engine always sends STANDARD):
   aws s3api put-object --bucket "$BUCKET" --key legion/refusal-test/3.txt --body refusal-test.txt \
     --if-none-match '*' --checksum-algorithm CRC32
   # A key outside legion/:
   aws s3api put-object --bucket "$BUCKET" --key refusal-test/4.txt --body refusal-test.txt \
     --if-none-match '*' --storage-class STANDARD --checksum-algorithm CRC32
   # A multipart upload, which cannot carry If-None-Match (`aws s3 cp` of a file over 8 MB starts with this call):
   aws s3api create-multipart-upload --bucket "$BUCKET" --key legion/refusal-test/5.txt --storage-class STANDARD
   rm refusal-test.txt
   ```

   **Do not try a PUT that should succeed.** Any object under `legion/` becomes the newest copy the checker reads (`deploy/aws/lambda/backup_check/handler.py`, by last-modified time). A test file fails it, so the alarm fires, and Object Lock keeps the file 35 days. Item 7 proves a PUT that should succeed. **If any line above succeeds, stop:** that rule does not hold. A PUT that succeeded made an object under Object Lock for 35 days, the newest copy if its key is under `legion/`. A multipart upload that started holds no object, and the bucket's lifecycle rule aborts it after a day.
7. **The engine's PUT lands, once.** The first copy's line in the job log says the copy was sent (HTTP 200, with `Content-MD5` into the Object Lock bucket). A second PUT to the same key answers 412.
8. **A ship keeps the worker's identity.** After the next ship, step 6's first read command still shows `legion-worker` (traced in the gcloud source, not yet observed).
9. **Memory holds.** On the first run with 1 GiB (step 11), read the job's peak memory in Cloud Run's metrics, and note it beside the dump size.
10. **The checker and its alarm work.** `aws lambda invoke` (step 13) answers `"ok": true`, the alarm email's confirmation link is clicked (step 8), and a day with no checker data fires the alarm.
11. **A copy restores.** `restore_drill.py` passes against a real copy (step 14), and once an old enough copy exists, against one fetched by its version id.
