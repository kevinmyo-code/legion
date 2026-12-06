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

with a comment above it naming ADR 0106. Commit it on its own. **Ship it from the laptop with `deploy/ship.py`**, the same way as step 12 (dry run first, then the real run): the GitHub ship path refuses any change to `server/Dockerfile` (`deploy/ship_checks.py`, `FROZEN`). Do not run `deploy/cloudrun/deploy.py` and `deploy_job.py` by hand for this: they replace the service's and the job's whole env with the laptop's `.env`, and drop silently every live setting `.env` lacks (step 12 says which). Debian trixie ships `age` for amd64 and arm64; no CI builds the image, so this ship is its first build.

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

Only after steps 10 and 11. The order matters, because the two ship paths guard the engine's settings differently:

- **The GitHub ship stops on any setting that is not live yet.** `deploy/ship_engine_deploy.sh` refuses a deploy that would add an env name the live service or job does not carry (only the switches committed in `deploy/ship_checks.py` may be added). So the four names cannot arrive through it.
- **It also stops on a live setting its `CLOUDRUN_ENV` secret lacks** ("the deploy would drop live env"). So once the four are live, that secret must name them, or every later GitHub ship stops.
- **The laptop ship, `deploy/ship.py`, may add names** and prints them. Its own guards: it refuses to start between :30 and :45 (the :40 cron), on a moved ref or one that is not a fast-forward, on a dirty deploy tree, while a Claude worker task runs, on a flag `.env` and `deploy/cloudrun/flags.yaml` disagree about, and on any live setting it would drop. Running `deploy/cloudrun/deploy.py` and `deploy_job.py` by hand has none of these: gcloud's `--env-vars-file` removes every live env setting before it adds the file's (gcloud 583, `command_lib/run/flags.py`).

**1. Add the four settings to the laptop's `.env`.** It is the one in the deploy tree `ship.py` builds from: `../legion-deploy/deploy/cloudrun/.env`. The first three come from `terraform -chdir=deploy/aws output engine_env`, and the fourth is step 4's public key:

```
LEGION_BACKUP_S3_BUCKET=<bucket>
LEGION_BACKUP_S3_REGION=us-east-2
LEGION_BACKUP_S3_ROLE_ARN=<writer role ARN>
LEGION_BACKUP_AGE_RECIPIENT=age1...
```

**2. Dry run from the laptop.** It reads the live engine and changes nothing:

```
git fetch origin
python deploy/ship.py --sha $(git rev-parse origin/dev) --deploy-tree ../legion-deploy \
    --worker-tree ../legion-claude-on --force --dry-run
```

`--force` is there because the engine may already run this commit (steps 10 and 11 shipped it); without it `ship.py` says "nothing to ship" and stops. Read its `env:` line: it should say `adds: LEGION_BACKUP_AGE_RECIPIENT LEGION_BACKUP_S3_BUCKET LEGION_BACKUP_S3_REGION LEGION_BACKUP_S3_ROLE_ARN`. If it adds any other name, find out why before the real run. If it stops with "the deploy would drop live service env" (or job env), a setting a GitHub ship turned on is missing from the laptop's `.env`: add each name it lists with its value from `deploy/ship_checks.py` `SWITCHED_ON`, or for `LEGION_BOOTSTRAP_HOUSEHOLD_ID` the live job's value, and run the dry run again.

**3. The same command without `--dry-run`** ships it.

**4. Put the four names where the GitHub ship reads them.** `CLOUDRUN_ENV` is a secret of the `production` environment and is replaced whole, never edited. The repository's tool rebuilds it from the live service's and job's own plain settings, which now carry the four; it never reads or prints a secret's value, and is safe to run twice:

```
bash deploy/cloudrun/github_setup.sh --github
```

It also re-applies the ship identity's grants and the `production` environment's settings, which already exist (`deploy/cloudrun/README.md`, "Shipping from GitHub").

**5. The next GitHub ship.** Its `live_code` and `expect_live_rev` inputs are the commit `ship.py` shipped and the revision it made. That revision carries `ship.py`'s `legion-sha` label, not the GitHub ship's `legion-commit` label, so the GitHub ship says the live code "rests on the pin" and goes on.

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
6. **The bucket policy refuses what it should,** tried by hand with your admin login, each answering 403 (AccessDenied):
   - a PUT with no `If-None-Match` header;
   - a PUT with storage class `GLACIER_IR`;
   - a PUT with no storage-class header at all (refused on purpose: the engine always sends `STANDARD`);
   - `aws s3 cp` of a file over 8 MB (the CLI then uploads in parts, which cannot carry `If-None-Match`).
   A test PUT that should succeed needs both `--if-none-match '*'` and `--storage-class STANDARD` and a key under `legion/`; without them it is refused for the wrong reason. A test object stays under Object Lock for 35 days.
7. **The engine's PUT lands, once.** The first copy's line in the job log says the copy was sent (HTTP 200, with `Content-MD5` into the Object Lock bucket). A second PUT to the same key answers 412.
8. **A ship keeps the worker's identity.** After the next ship, step 6's first read command still shows `legion-worker` (traced in the gcloud source, not yet observed).
9. **Memory holds.** On the first run with 1 GiB (step 11), read the job's peak memory in Cloud Run's metrics, and note it beside the dump size.
10. **The checker and its alarm work.** `aws lambda invoke` (step 13) answers `"ok": true`, the alarm email's confirmation link is clicked (step 8), and a day with no checker data fires the alarm.
11. **A copy restores.** `restore_drill.py` passes against a real copy (step 14), and once an old enough copy exists, against one fetched by its version id.
