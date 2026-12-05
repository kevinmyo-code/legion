# Setting up the off-cloud backup on AWS

The decision is [ADR 0106](adr/0106-off-cloud-backup-copy-on-aws.md), and the code is `deploy/aws/`. To restore, see [aws-backup-restore.md](aws-backup-restore.md).

**This is optional.** LEGION runs the same without it. Each step says what it is for and what it teaches. The whole thing fits in one sitting of about two hours, most of it waiting on email and sign-in pages. **Spending:** under $0.01 a month at today's dump size (the ADR has the arithmetic), with a budget alert at $1.

Run the commands in Git Bash from the repository root. Where a command shows `<like-this>`, put in your own value. Commit none of those values: account numbers, emails and key files never go in the repository.

## 0. Tools (once per machine)

```
winget install Hashicorp.Terraform Amazon.AWSCLI FiloSottile.age
```

PostgreSQL 17's binaries are needed for the restore drill only (step 12). Set `LEGION_PG_BIN_DIR` to their `bin` folder when they are not on PATH.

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

*Why:* this signs you in with short-lived credentials that expire on their own, so no access key sits in a file.
*Teaches:* how humans get into AWS without long-lived keys, the same idea the engine uses in step 7.

From here on, `export AWS_PROFILE=legion-admin` in each new shell, and `aws sso login` when it says the session expired.

## 4. Make the household's backup key

```
age-keygen -o legion-backup.agekey
```

It prints `Public key: age1...`. Keep that line; it is not a secret. **The file is the secret.** Put it in your password manager and on one offline copy (a USB stick in a drawer). Then delete it from the laptop, or keep it only somewhere you would keep a passport scan.

*Why:* the engine encrypts every copy to this key before it leaves Google, so neither Google nor AWS can read the copies. **Lose both copies of this file and every S3 backup is unreadable.**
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

## 6. Find the Google identity that will write the backups

The Cloud Run job runs as the default compute service account. Read its numeric uniqueId. This is read-only:

```
gcloud iam service-accounts describe <project-number>-compute@developer.gserviceaccount.com --format='value(uniqueId)'
```

*Why:* AWS will trust exactly this identity, and nothing else on Google, to write backups.

## 7. First apply, from your laptop

```
cd deploy/aws
terraform init \
  -backend-config="bucket=$STATE" -backend-config="key=legion/aws-backup.tfstate" \
  -backend-config="region=us-east-2" -backend-config="use_lockfile=true"
terraform apply \
  -var="state_bucket=$STATE" \
  -var="google_service_account_unique_id=<uniqueId from step 6>" \
  -var="github_repository=<owner>/<repo>" \
  -var="alert_email=<your email>"
```

Read the plan before typing `yes`: about 30 resources, nothing destroyed. Then commit the `.terraform.lock.hcl` that `init` wrote, in a normal commit. Afterwards `terraform output` prints the engine settings for step 10.

*Why from the laptop:* the roles GitHub would use do not exist until this apply creates them. Any later change to `iam_deploy.tf` also runs from here, because the apply role cannot change the deploy layer.
*Teaches:* IAM roles, trust policies, a permissions boundary, Lambda, EventBridge Scheduler, CloudWatch, SNS and Budgets, all in one plan you can read.

## 8. Confirm the alarm email

AWS sends "AWS Notification - Subscription Confirmation" to the alert address. Click its link. Until you do, the missing-backup alarm has nowhere to go. Budget emails need no confirmation.

## 9. Let GitHub plan and apply

```
gh variable set AWS_ACCOUNT_ID --body "$ACCOUNT"
gh variable set AWS_REGION --body us-east-2
gh variable set AWS_STATE_BUCKET --body "$STATE"
gh variable set GCP_BACKUP_SA_UNIQUE_ID --body "<uniqueId>"
gh variable set AWS_ALERT_EMAIL --body "<your email>"
```

These are variables, not secrets: none is a credential, and the workflow masks them in its public logs. From now on, a pull request that touches `deploy/aws/` gets a read-only plan. To apply, go to **Actions, AWS backup slice, Run workflow** on `dev` with `apply`.

*Teaches:* OIDC federation from GitHub. The workflow proves which repository and branch it is, and AWS hands it a role for an hour.

## 10. Switch the engine's copy on

Put the four settings in `deploy/cloudrun/.env`, and in the `CLOUDRUN_ENV` secret if you ship from GitHub. The first three come from `terraform output engine_env`, and the fourth is step 4's public key:

```
LEGION_BACKUP_S3_BUCKET=<bucket>
LEGION_BACKUP_S3_REGION=us-east-2
LEGION_BACKUP_S3_ROLE_ARN=<writer role ARN>
LEGION_BACKUP_AGE_RECIPIENT=age1...
```

Then ship as usual. The image must include this branch's Dockerfile, which adds `age`.

## 11. First copy

The simplest way is to wait for the 1st, when the monthly job runs on its own. To see it now, run the job once by hand:

```
gcloud run jobs execute legion-worker --region us-south1 --args=manage.py,backup_nightly --wait
```

**A run by hand is a whole backup, with costs.** It pulls a full dump out of Supabase, about 120 MB on the wire, against the monthly egress cap the backup went monthly to save. It also adds a day folder on Drive, and Drive's retention then trashes the oldest of its twelve. Do it once, not as a habit. In the job's log, the backup line now ends with `Off-cloud copy: s3://.../legion/<date>/legion-<date>.dump.age, N bytes, age-encrypted.` If it says `NOT sent`, the rest of the line says why: an STS refusal means steps 6 and 7 disagree about the uniqueId.

Then check it from the AWS side without waiting a day:

```
aws lambda invoke --function-name legion-backup-check --cli-binary-format raw-in-base64-out --payload '{}' /dev/stdout
```

It answers `"ok": true`.

## 12. First restore

Follow [aws-backup-restore.md](aws-backup-restore.md). Until a restore has passed, this is not a backup.
