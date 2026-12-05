---
status: proposed
decided: 2026-12-05
decided-by: orchestrator
source: "[[decisions#2026-12-05 - An off-cloud backup copy on AWS (proposed)]]"
tags: [adr]
---

# 106. An off-cloud copy of the monthly backup, on AWS, optional and additive

## Standing

**Proposed, nothing applied.** The code is in the repository and switched off; no AWS account exists yet. Four things are Kevin's rulings (2026-12-05, relayed by the orchestrator): learn AWS by using it for something real, start with a backup slice, the database stays where it is, and the budget may grow a little. **Every design pick below is the builder's proposal**, open to change before the first apply.

**AWS is optional and additive.** A clone with no AWS account runs exactly as before: with the four engine settings unset, `server/ingest/offsite.py` does nothing, and `.github/workflows/aws.yml` skips plan and apply with a line in the run summary. Nothing Kevin hosts serves anyone else; the bucket is the household's own ([[0003-clone-and-run]], [[0044-django-is-the-engine]]).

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
| **(b)** The engine pushes: the Cloud Run job's service account presents a Google-signed ID token to AWS STS (`AssumeRoleWithWebIdentity`) and PUTs the encrypted dump | **Chosen.** It reuses the file the job already made: no second `pg_dump`, so no new Supabase egress (the reason the backup went monthly). AWS grants Google the least it can: PUT under one prefix of one bucket, for fifteen minutes. AWS holds no grant into Google at all. |
| **(c)** A scheduled GitHub Actions job with OIDC to both clouds copies it, and no Lambda | **Rejected.** It has the same Drive problem as (a). Running its own `pg_dump` instead would put database read credentials in GitHub and double the egress. Scheduled workflows also stop after 60 days without a push. |

So the Lambda is not on the data path. It does what a Lambda is good at: **once a day, EventBridge Scheduler runs it**, it finds the newest copy, checks its age (alarm past 34 days), size (alarm under 5 MB) and that it begins with the `age` header, rejecting a plaintext `PGDMP`, and reports `BackupOk`. A CloudWatch alarm emails when `BackupOk` drops below 1, and also when the checker stops reporting, counting missing data as a failure. With a one-day period, expect that alarm within about two days.

**Trust.** AWS knows `accounts.google.com` as a built-in web identity provider. The writer role's trust requires `accounts.google.com:aud` (which AWS maps to the token's `azp`) and `accounts.google.com:sub` to equal the service account's numeric uniqueId, and `accounts.google.com:oaud` to equal the audience `legion-backup-s3` (IAM condition keys reference, read 2026-12-05). **The web service runs as the same service account as the job** (`gcloud run ... describe`, 2026-12-05), so it could assume the role too. That is why the role may only PUT: no read, no list, no delete.

**Encryption end to end.** The engine encrypts with [age](https://age-encryption.org) to the household's public key (`LEGION_BACKUP_AGE_RECIPIENT`) before the bytes leave. The private key lives only with the household, offline; it is never on Google, AWS or GitHub. S3's own SSE-S3 is a second layer. A customer-managed KMS key is not used: it would cost more than everything else here and would not keep AWS out.

**No AWS SDK on the engine.** `server/requirements.txt` changes only by ruling. The STS call is unsigned, and the one S3 PUT is signed with Signature Version 4 in about 40 lines on `requests`. Those lines reproduce AWS's published SigV4 test vectors (`server/tests/test_offsite.py`). The engine image gains the stock `age` package.

**The bucket.** Versioned, public access blocked, TLS required, writes allowed only under `legion/`. Object Lock in **GOVERNANCE** mode for 35 days on every version, so the newest monthly copy is always under lock. No role in the slice holds `s3:BypassGovernanceRetention`; the account's own admin still can, which is the point of GOVERNANCE while the slice is new. A copy moves to Glacier Instant Retrieval after 30 days (still readable in milliseconds) and expires at 366 days, which keeps about twelve, the same as Drive. **MFA delete was considered and not used.** Only the root user can switch it on, through the API with root access keys, which this setup never creates. Terraform cannot manage it, and Object Lock answers the same threat.

**Deploys.** Terraform (`deploy/aws/`), state in an S3 bucket with S3-native locking. Terraform over CDK because the repo's other infrastructure is shell and Python around `gcloud`, and HCL is the more portable thing to learn. GitHub Actions assumes one of two roles by OIDC:

- **plan:** read-only, for same-repository pull requests and dispatched runs.
- **apply:** only for dispatched runs on `dev`. It cannot change itself, the plan role, the OIDC provider or the permissions boundary. Every role it creates or edits must carry the boundary, which caps it at what the slice uses.

Both are explicitly denied reading or deleting a backup. The first apply runs from the household's laptop, because the deploy roles do not exist until it does. The engine sends `Content-MD5`, the integrity header S3 requires on a PUT into an Object Lock bucket, plus the signed SHA-256 of the body.

## Cost per month, with the arithmetic

The prices are AWS's published list prices for `us-east-2`, which match `us-east-1`. They were not re-read today; check them against the pricing pages before the first apply. One copy is 55,750,826 bytes (0.052 GiB), measured on 2026-12-01. `age` adds about 0.02 percent.

| Item | Arithmetic | USD |
|---|---|---|
| Newest copy in S3 Standard | 0.052 GB x $0.023 | 0.0012 |
| Eleven older copies in Glacier IR | 0.572 GB x $0.004 | 0.0023 |
| PUT + lifecycle transition | 1 x $0.005/1000 + 1 x $0.02/1000 | 0.00003 |
| Daily check (30 LIST, 30 ranged GET) | 30 x $0.005/1000 + 30 x $0.01/1000 | 0.0005 |
| Lambda, 30 runs of 128 MB for about 1 s | 3.8 GB-s, inside the always-free 400,000 GB-s | 0 |
| EventBridge Scheduler, 30 invocations | inside the free 14 million a month | 0 |
| CloudWatch: 2 custom metrics, 1 alarm, logs | inside the always-free 10 metrics, 10 alarms and 5 GB of logs | 0 |
| SNS email, AWS Budgets (1 budget, no actions) | free tier; one budget is within the free allowance | 0 |
| Google egress from Cloud Run to S3 | 0.052 GiB, inside Cloud Run's free North America egress (unchecked today); $0.006 at $0.12/GiB if not | 0 to 0.006 |
| **Total** | | **about $0.004, under $0.01** |

**Free-tier caveats.** If something else in the account used up the CloudWatch allowance, the metrics and alarm would add $0.70 ($0.30 x 2 + $0.10). A monthly restore drill of a copy older than 30 days adds Glacier IR retrieval, 0.052 GB x $0.03 = $0.0016. Downloads stay inside the always-free 100 GB of data out. New accounts get credits (research note, `stack-research-1205`). The budget is $5 a month and emails at $1 actual or $5 forecast. It counts **gross** cost (credits and refunds excluded), so it still speaks while credits pay the bill.

## Not moved

The system of record (Supabase Postgres) and the engine (Cloud Run) stay where they are. The Drive copy and its drill are unchanged. Media is still not backed up anywhere (ADR 0041 gap). The Drive copy stays unencrypted by LEGION.

## Known limits

- **Untested against real AWS.** No account exists. CI proves the Terraform is formatted and valid, and the tests prove the signer, the encryption round trip with the stock `age` CLI, the checker's verdicts, and the restore drill end to end on a synthetic dump (real `pg_dump`, `pg_restore` and `age`). The engine image's new `age` package is not built by any CI workflow; Debian trixie ships it for amd64 and arm64. The first real PUT, the trust policy and the deploy roles' permissions are first proven at `docs/aws-setup.md` steps 7 to 11.
- **The S3 copy is still on AWS, and so is the database** (Supabase, `us-east-1`). It sits in a different account and region, but an AWS-wide failure, or a problem with the household's own AWS account, would reach both. The Drive copy is the only copy off AWS, so it is not retired by this.
- **The copy is only as fresh as the monthly dump**, so up to a month of data loss, the same as Drive.
- **The copy runs only if the Drive backup succeeded.** It runs after the Drive upload inside the same job, so a dead Drive login means no S3 copy that month. The alarm says so within days. Decoupling them is a follow-up if it ever matters.
- **Losing the age private key loses every S3 copy.** Keep two offline copies of it, with no exceptions.
- **A forgotten memory or deleted row stays in up to twelve monthly copies** for a year, as it already does on Drive ([[0075-memory-lives-on-the-engine]] says forgetting is a hard delete in the live store).
- **GOVERNANCE, not COMPLIANCE**, so the account admin can still delete inside the lock window. Moving to COMPLIANCE is a one-line change and cannot be undone for the objects it covers.
- **The restore drill is run by hand** (`deploy/aws/restore_drill.py`). An automated drill would need the private key somewhere other than the household's hands; `docs/aws-backup-restore.md` sketches the options and builds none.
