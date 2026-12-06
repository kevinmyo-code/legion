---
status: proposed
decided: 2026-12-05
decided-by: orchestrator
source: "[[decisions#2026-12-05 - An off-cloud backup copy on AWS (proposed)]]"
tags: [adr]
---

# 106. An off-cloud copy of the monthly backup, on AWS, optional and additive

## Standing

**Proposed, nothing applied.** The code is in the repository and switched off; no AWS account exists yet. Four things are Kevin's rulings (2026-12-05, relayed by the orchestrator): learn AWS by using it for something real, start with a backup slice, the database stays where it is, and the budget may grow a little. **Every design pick below is a proposal** (the builder's, revised after a blind review on 2026-12-05), open to change before the first apply. Two steps wait on the owner's ruling before the engine's copy can be switched on: adding `age` to the engine image, and raising the worker job's memory (`docs/aws-setup.md` steps 10 and 11).

**AWS is optional and additive.** A clone with no AWS account runs exactly as before: with the four engine settings unset, `server/ingest/offsite.py` does nothing, and `.github/workflows/aws.yml` skips its plan job (it has no apply job) with a line in the run summary. Nothing Kevin hosts serves anyone else; the bucket is the household's own ([[0003-clone-and-run]], [[0044-django-is-the-engine]]).

## Context

`backup_nightly` (`server/ingest/backup.py`, `run_backup`) runs on the 1st of each month (`deploy/crontab`). It writes one `pg_dump -Fc` of the `django`, `public` and `private` schemas (about 56 MB on 2026-12-01, read from the job's log) to the operator household's **Google Drive** through that household's own OAuth login, keeping 12. `manage.py restore_backup` drills a restore from Drive into a throwaway database and checks row counts and constraints against live.

Three facts the brief did not have, each checked 2026-12-05:

- **There is no Google Cloud Storage bucket to copy from.** The dump goes to a person's Drive through a user OAuth session (`drive.file` scope). A service account cannot see it.
- **The dump is NOT encrypted by LEGION.** It is a plain `pg_dump` archive. Drive encrypts at rest with Google's keys, so Google can read it, and anyone who gets into that Drive can too. That stays true of the Drive copy; this ADR fixes it only for the new copy.
- **The database is not on Google.** It is Supabase Postgres, and the Supabase project runs on AWS `us-east-1` (Supabase project record). The engine (Cloud Run) and the Drive copy are on Google. So the new copy goes in a **different AWS region** (`us-east-2` by default) under the **household's own account**, which shares nothing with Supabase's.

## Decision (proposed)

**How the dump gets from Google to S3 with no long-lived key on either side.**

| Option | Verdict |
|---|---|
| **(a)** A Lambda pulls the newest dump from Google, using Google workload identity federation from AWS | **Rejected.** There is no Google bucket. Reading the Drive copy needs the operator's OAuth refresh token on AWS, a long-lived Google credential. Adding a Google bucket first means a second copy on Google, a write grant there, and an AWS role that can read Google: more standing privilege for the same result. |
| **(b)** The engine pushes: the worker job's service account presents a Google-signed ID token to AWS STS (`AssumeRoleWithWebIdentity`) and PUTs the encrypted dump | **Chosen.** It reuses the file the job already made: no second `pg_dump`, so no new Supabase egress (the reason the backup went monthly). AWS grants Google the least it can: PUT under one prefix of one bucket, for fifteen minutes. AWS holds no grant into Google at all. |
| **(c)** A scheduled GitHub Actions job with OIDC to both clouds copies it, and no Lambda | **Rejected.** It has the same Drive problem as (a). Running its own `pg_dump` instead would put database read credentials in GitHub and double the egress. Scheduled workflows also stop after 60 days without a push. |

So the Lambda is not on the data path. It does what a Lambda is good at: **once a day, EventBridge Scheduler runs it**, it finds the newest copy, checks its age (alarm past 34 days), size (alarm under 5 MB) and that it begins with the `age` header, rejecting a plaintext `PGDMP`, and reports `BackupOk`. A CloudWatch alarm emails when `BackupOk` drops below 1, and also when the checker stops reporting, counting missing data as a failure. With a one-day period, expect that alarm within about two days. The checker keeps a ranged `GetObject` of the first 64 bytes, because no metadata call can say whether a file is age-encrypted; it can only ever read ciphertext.

**Trust.** AWS knows `accounts.google.com` as a built-in web identity provider. The writer role's trust requires `accounts.google.com:aud` (which AWS maps to the token's `azp`) and `accounts.google.com:sub` to equal the service account's numeric uniqueId, and `accounts.google.com:oaud` to equal the audience `legion-backup-s3` (IAM condition keys reference, read 2026-12-05). **That account is a dedicated one, `legion-worker`, made before the first apply** (`docs/aws-setup.md` step 6), never the default compute account. Today the worker job and the web service both run as the default compute account (`gcloud run ... describe`, 2026-12-05), so trusting it would let the web service write backups too. The worker job runs every scheduled task, not only the backup, so those tasks share the identity; a separate backup-only job is the further step if that ever matters. The separation holds only while the web service's account cannot act as `legion-worker` (no project-level Editor, Owner, Service Account User or Token Creator); step 6 says how to check. It also adds a standing duty: every new secret is granted to both accounts, because the README's grant steps and the ship's readable-secret check name the compute account only, and a worker that cannot read a mounted secret does not start, so no scheduled task runs, the Drive backup included.

**What a compromised writer can and cannot do.** Anyone holding the worker's Google identity, or a fifteen-minute session minted from it, **can** add new objects under `legion/`, of any size (nothing in IAM caps an object's size), in STANDARD only, until the $5 budget alarm emails. Junk of 5 MB or more that begins with the age header and is newer than the real copy keeps the daily check green; the monthly restore drill is what catches that. It **cannot** read or list a copy (no `GetObject` or `ListBucket`), delete one (no `DeleteObject`, and Object Lock holds every version 35 days), shorten one (noncurrent versions live as long as current ones), or replace one: the bucket policy refuses any `PutObject` without `If-None-Match`, and with it S3 refuses a key that exists. The same policy refuses multipart uploads and copies, since those cannot carry the header. It cannot change the bucket's settings, the lock or the lifecycle.

**Encryption end to end.** The engine encrypts with [age](https://age-encryption.org) to the household's public key (`LEGION_BACKUP_AGE_RECIPIENT`) before the bytes leave, and refuses to send a file that does not begin with age's header. **Where the private key may live:** it is made in the household's home folder, never inside the repository (`*.agekey` is ignored), copied to two offline places (a USB stick at home and a paper copy elsewhere), then deleted from the laptop. It is never on the engine, in Google Drive, in AWS or in GitHub. A password manager is allowed as a third place, and it is a place: its vendor plus the household's master password then stand between the key and every copy. Not a Google account's password manager, so the key and the Drive copy never share one login. S3's own SSE-S3 is a second layer. A customer-managed KMS key is not used: it would cost more than everything else here and would not keep AWS out.

**No AWS SDK on the engine.** `server/requirements.txt` changes only by ruling. The STS call is unsigned, and the one S3 PUT is signed with Signature Version 4 on `requests`. The signer reproduces AWS's published SigV4 test vectors and the S3 API Reference's PUT Object example, and matches botocore's signer for the exact headers the engine sends (`server/tests/test_offsite.py` names each source). **The engine image does not carry `age` yet.** `server/Dockerfile` is frozen for the GitHub ship path (`deploy/ship_checks.py`), and a new package in the image is a ruling: `docs/aws-setup.md` step 10 has the exact line and a ship by hand. Until then, with the copy switched on, the backup line says nothing was sent because `age` is not installed.

**What the S3 step can and cannot cost the Drive backup.** An error or the task timeout cannot cost it its record: the step runs after the Drive upload, never raises (and `run_backup` guards it in case a bug makes it), and stops by a hard deadline: at most 180 s after it starts, and ending 120 s before the task's 600 s limit counted from the start of the backup. Nothing starts after the deadline: the identity token is one metadata request and the STS call one more, each under connect and read timeouts (10 s and 20 s), and the upload checks the deadline on every read of the body until its last byte has gone out. Those timeouts bound what is left after it. If the whole body went out and S3 never answered, the line says the copy is not confirmed, never not sent. **A kill or an out-of-memory end is not covered:** the run row is saved only after the step returns (`server/ingest/jobs.py`), so the process dying during the step loses the record of a Drive upload that did happen, and the task's retry makes a second `pg_dump`. Step 11's memory raise is what makes that unlikely (reasoned, not measured). A task killed at its limit would be retried with a second `pg_dump`; the deadline is what keeps the S3 step from causing that. One retry on a transient answer (a 5xx, or a conditional-write conflict) runs only when the time left fits another attempt as long as the first. A retry that finds the key already taken is reported as **not confirmed**, never as sent or not sent. **Memory:** the job's `/tmp` is in memory, so while `age` runs both the dump and its encrypted copy are held: about twice the dump plus the process (112 MB of files at 56 MB). The plain dump is deleted once sealed. Raising the job to 1 GiB is step 11, the owner's call because it changes the cost of every worker task.

**The bucket.** Versioned, public access blocked (and blocked for the whole account), TLS required, writes allowed only under `legion/`, only with `If-None-Match`, only in STANDARD. Each copy's key ends in a random part, so a rerun adds a copy instead of colliding. Object Lock in **GOVERNANCE** mode for 35 days on every version, so the newest monthly copy is always under lock. No role in the slice holds `s3:BypassGovernanceRetention`; the account's own admin still can, which is the point of GOVERNANCE while the slice is new. A copy moves to Glacier Instant Retrieval after 30 days (still readable in milliseconds), stays current for 183 days and is then kept as a noncurrent version for another 183: about a year, twelve copies, the same as Drive. Noncurrent versions live as long as current ones, so a version made noncurrent early still lives at least that long. **MFA delete was considered and not used.** Only the root user can switch it on, through the API with root access keys, which this setup never creates. Terraform cannot manage it, and Object Lock answers the same threat.

**Deploys.** Terraform (`deploy/aws/`), state in an S3 bucket with S3-native locking. Terraform over CDK because the repo's other infrastructure is shell and Python around `gcloud`, and HCL is the more portable thing to learn. **GitHub only plans.** One read-only role, explicitly denied reading or deleting a backup, trusts this repository by its immutable id and `.github/workflows/aws.yml` by `job_workflow_ref`, on a pull request or on `dev`. **There is no apply role in v1:** every apply runs from the household's laptop with its IAM Identity Center login, so no workflow, branch or pull request can change the account. The engine sends `Content-MD5`, the integrity header S3 requires on a PUT into an Object Lock bucket, plus the signed SHA-256 of the body.

## Cost per month, with the arithmetic

The prices are AWS's published list prices for `us-east-2`, which match `us-east-1`, checked against the pricing pages on 2026-12-05 (blind review). One copy is 55,750,826 bytes (0.052 GiB), measured on 2026-12-01. `age` adds about 0.02 percent.

| Item | Arithmetic | USD |
|---|---|---|
| Newest copy in S3 Standard | 0.052 GB x $0.023 | 0.0012 |
| Eleven older copies in Glacier IR | 0.572 GB x $0.004 | 0.0023 |
| PUT + lifecycle transition | 1 x $0.005/1000 + 1 x $0.02/1000 | 0.00003 |
| Daily check (30 LIST, 30 ranged GET of a Standard copy) | 30 x $0.005/1000 + 30 x $0.0004/1000 | 0.0002 |
| Lambda, 30 runs of 128 MB for about 1 s | 3.8 GB-s, inside the always-free 400,000 GB-s | 0 |
| EventBridge Scheduler, 30 invocations | inside the free 14 million a month | 0 |
| CloudWatch: 2 custom metrics, 1 alarm, logs | inside the always-free 10 metrics, 10 alarms and 5 GB of logs | 0 |
| SNS email, AWS Budgets (1 budget, no actions) | free tier; one budget is within the free allowance | 0 |
| Google egress from Cloud Run to S3 | 0.052 GiB, inside Cloud Run's free North America egress (unchecked today); $0.006 at $0.12/GiB if not | 0 to 0.006 |
| **Total** | | **about $0.004, under $0.01** |

**Free-tier caveats.** If something else in the account used up the CloudWatch allowance, the metrics and alarm would add $0.70 ($0.30 x 2 + $0.10). A daily check in the day or so the newest copy is in Glacier IR reads at $0.01 per 1,000 instead, still under a cent. A monthly restore drill of a copy older than 30 days adds Glacier IR retrieval, 0.052 GB x $0.03 = $0.0016. Downloads stay inside the always-free 100 GB of data out. New accounts get credits (research note, `stack-research-1205`). The budget is $5 a month and emails at $1 actual or $5 forecast. It counts **gross** cost (credits and refunds excluded), so it still speaks while credits pay the bill. Raising the worker job to 1 GiB (step 11) is a Google cost, not in this table.

## Not moved

The system of record (Supabase Postgres) and the engine (Cloud Run) stay where they are. The Drive copy and its drill are unchanged. Media is still not backed up anywhere (ADR 0041 gap). The Drive copy stays unencrypted by LEGION.

## Known limits

- **Untested against real AWS.** No account exists. CI proves the Terraform is formatted and valid, and the tests prove the signer, the encryption round trip with the stock `age` CLI, the deadline and retry paths, the checker's verdicts, and the restore drill end to end on a synthetic dump (real `pg_dump`, `pg_restore` and `age`). Unproven until an account exists: the first real PUT, the writer's trust policy, the bucket policy's `If-None-Match` and storage-class denies against real requests, the plan role's `repository_id` and `job_workflow_ref` conditions, the dedicated Google account's grants, and whether a later ship keeps the job's service account. `docs/aws-setup.md` steps 6 to 13 are where each is first seen.
- **The S3 copy is still on AWS, and so is the database** (Supabase, `us-east-1`). It sits in a different account and region, but an AWS-wide failure, or a problem with the household's own AWS account, would reach both. The Drive copy is the only copy off AWS, so it is not retired by this.
- **The copy is only as fresh as the monthly dump**, so up to a month of data loss, the same as Drive.
- **The copy runs only if the Drive backup succeeded.** It runs after the Drive upload inside the same job, so a dead Drive login means no S3 copy that month. The alarm says so within days. Sending it anyway is open question 3.
- **Losing the age private key loses every S3 copy.** Keep both offline copies, with no exceptions.
- **A forgotten memory or deleted row stays in up to twelve monthly copies** for a year, as it already does on Drive ([[0075-memory-lives-on-the-engine]] says forgetting is a hard delete in the live store).
- **GOVERNANCE, not COMPLIANCE**, so the account admin can still delete inside the lock window. Moving to COMPLIANCE is a one-line change and cannot be undone for the objects it covers.
- **The restore drill is run by hand** (`deploy/aws/restore_drill.py`). An automated drill would need the private key somewhere other than the household's hands; `docs/aws-backup-restore.md` sketches the options and builds none.

## Open questions (proposals, not rulings)

| Question | Builder's pick | Reviewer's pick (blind review, 2026-12-05) |
|---|---|---|
| 1. Object Lock: GOVERNANCE or COMPLIANCE? | GOVERNANCE until one restore has passed | GOVERNANCE first, COMPLIANCE after a passed restore |
| 2. A separate Google identity for the job? | Yes, as a follow-up | Yes, before the first apply. Now step 6 of the setup |
| 3. Send the S3 copy when the Drive upload fails? | Not now | Yes, as the first follow-up |
| 4. Add `age` to the engine image? | Add it in the branch | Only by ruling, shipped by hand (step 10) |
| 5. Raise the worker job to 1 GiB? | Not raised | Before the copy is switched on (step 11) |
