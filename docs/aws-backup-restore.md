# Restoring the off-cloud backup from S3

This is the restore for the S3 copy that [ADR 0106](adr/0106-off-cloud-backup-copy-on-aws.md) adds. The Drive copy has its own drill, `manage.py restore_backup <date>`, in `server/ingest/management/commands/restore_backup.py`. Setup is [aws-setup.md](aws-setup.md).

CI runs this same script end to end on every change to `deploy/aws/`, against a synthetic dump with real `pg_dump`, `pg_restore` and `age` (`deploy/aws/tests/test_restore_drill_end_to_end.py`).

**What you need:** the AWS CLI signed in (`aws sso login`, profile from setup step 3), the household key file from setup step 4, `age`, and PostgreSQL 17's binaries. Set `LEGION_PG_BIN_DIR` if they are not on PATH. The bucket's name comes from `terraform -chdir=deploy/aws output engine_env`.

**Nothing here touches the live database.** Everything restores into a cluster made for the purpose and deleted after.

## The drill, one command

```
python deploy/aws/restore_drill.py --bucket <bucket> --identity <USB path>/legion-backup.agekey
```

It prints each step and ends with `DRILL PASSED` or `DRILL FAILED: <why>`, and exits non-zero when it fails. Add `--key legion/<date>/legion-<date>-<random>.dump.age` to drill an older copy (each copy's key ends in a random part, so no copy can ever be written over), use `--file <copy.dump.age>` instead of `--bucket` for a copy already downloaded, and add `--keep` to keep the decrypted dump and the cluster for a look. `--keep` leaves a **decrypted** copy on disk, so delete it after.

Run it after setup, after any change to `deploy/aws/` or `server/ingest/offsite.py`, and once a month after the 1st.

**If the newest copy fails the drill, drill the previous one by date** with `--key` (list them with `aws s3 ls s3://<bucket>/legion/ --recursive`). A writer that can add objects can add junk that keeps the daily check green, so the newest copy is not always the household's.

## The same steps by hand

Do it this way the first time, to see what the script does.

**1. Find and download the newest copy.**

```
BUCKET=<bucket>
KEY=$(aws s3api list-objects-v2 --bucket "$BUCKET" --prefix legion/ --query 'sort_by(Contents, &LastModified)[-1].Key' --output text)
aws s3 cp "s3://$BUCKET/$KEY" legion.dump.age
```

A copy older than 30 days is in Glacier Instant Retrieval: it downloads just as fast and costs $0.03 per GB to read. A rerun on the same day adds a second copy beside the first; it never replaces one.

A copy older than 183 days is no longer listed: it is kept as a noncurrent version for another 183 days. Find it and download it by its version id, then drill it with `--file`:

```
aws s3api list-object-versions --bucket "$BUCKET" --prefix legion/ --query 'Versions[].[Key,VersionId,LastModified]' --output text
aws s3api get-object --bucket "$BUCKET" --key <key> --version-id <version id> legion.dump.age
```

**2. Decrypt.**

```
age --decrypt --identity <USB path>/legion-backup.agekey --output legion.dump legion.dump.age
head -c 5 legion.dump    # PGDMP
```

**3. Start a throwaway Postgres 17.**

```
initdb -D drill-pg -U postgres -A trust -E UTF8
pg_ctl -D drill-pg -l drill-pg.log -w -o "-p 55432 -c listen_addresses=localhost" start
psql -h localhost -p 55432 -U postgres -c "create database drill"
psql -h localhost -p 55432 -U postgres -d drill -c 'create schema extensions; create extension "uuid-ossp" with schema extensions; create extension pgcrypto with schema extensions'
```

The live database keeps `uuid-ossp` and `pgcrypto` in Supabase's `extensions` schema (read 2026-12-05), so the restore expects them there.

**4. Restore.**

```
pg_restore --no-owner --no-privileges -h localhost -p 55432 -U postgres -d drill legion.dump
```

Exactly one error is expected, `schema "public" already exists`, because every new database has `public`. Any other `pg_restore: error:` line means the restore failed. This is the same rule as `backup.pg_restore` in `server/ingest/backup.py`.

**5. Check it.** First, every foreign key in the dump came back. These two numbers must be equal:

```
pg_restore -l legion.dump | grep -v '^;' | grep -c ' FK CONSTRAINT '
psql -h localhost -p 55432 -U postgres -d drill -At -c "select count(*) from pg_constraint c join pg_namespace n on n.oid = c.connamespace where c.contype = 'f' and c.conparentid = 0 and n.nspname in ('django','public','private')"
```

Then the rows, one line per table:

```
psql -h localhost -p 55432 -U postgres -d drill -At -c "select n.nspname||'.'||c.relname, (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from %I.%I', n.nspname, c.relname), false, true, '')))[1]::text from pg_class c join pg_namespace n on n.oid = c.relnamespace where c.relkind in ('r','p') and n.nspname in ('django','public','private') order by 1"
```

Row counts cannot be compared with live, because the copy is up to a month old. Read them for sense instead: households, events and ledger rows present and non-zero. Equal row counts with a missing foreign key is the failure the first check exists for.

**6. Clean up.**

```
pg_ctl -D drill-pg -m fast -w stop
rm -rf drill-pg drill-pg.log legion.dump legion.dump.age
```

## Restoring for real

To move LEGION onto a restored database, restore into the new server the same way (steps 2 and 4). Then follow `deploy/vm/PROVISION.md` section 8: count every table both sides and repoint the phones only when the counts match. That is a migration with its own sitting, not part of this drill.

## A scheduled drill (designed, not built)

An automated monthly drill needs the private key somewhere a machine can reach without the household. Each option weakens that:

| Option | Where the key would live | Verdict |
|---|---|---|
| GitHub Actions monthly job with a read-only OIDC role | a GitHub secret | Rejected for now: GitHub could then read every copy |
| A Fargate task or Lambda in the account | AWS Secrets Manager ($0.40 a month) | Rejected for now: AWS could then read every copy, which is what client-side encryption prevents |
| A second age recipient used only for drills, its key in one of the above | that place, for a key that opens every copy | The same trade, only named differently |
| **The household's laptop, by hand, monthly** (`restore_drill.py`) | **the household** | **Proposed.** The checker Lambda already alarms on a missing, small or unencrypted copy every day |

If an unattended drill is wanted later, the smallest honest version runs on the Alienware's existing worker schedule. The key stays on that machine, and AWS still sees only ciphertext.
