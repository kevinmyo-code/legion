# The one way in for a backup: the Cloud Run job's Google service account, trading a Google-signed
# ID token for fifteen-minute credentials (AssumeRoleWithWebIdentity). Nothing long-lived exists on
# either side. accounts.google.com is a built-in AWS web identity provider, so no OIDC provider
# resource is needed for it.
#
# Google service-account ID tokens carry azp = sub = the account's uniqueId and aud = the audience
# asked for. For Google, AWS maps accounts.google.com:aud to azp when azp is set, and
# accounts.google.com:oaud to aud (IAM condition keys reference, read 2026-12-05).

data "aws_iam_policy_document" "writer_trust" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = ["accounts.google.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "accounts.google.com:aud"
      values   = [var.google_service_account_unique_id]
    }
    condition {
      test     = "StringEquals"
      variable = "accounts.google.com:sub"
      values   = [var.google_service_account_unique_id]
    }
    condition {
      test     = "StringEquals"
      variable = "accounts.google.com:oaud"
      values   = [local.google_audience]
    }
  }
}

# PUT only, under one prefix. No read, no list, no delete. With the bucket policy (bucket.tf: every
# PUT must carry If-None-Match, STANDARD only), a stolen session can add new objects and can never
# read, remove, shorten or replace one. Nothing in IAM caps an object's size. The trusted identity
# is the worker job's own service account, which the web service does not run as
# (docs/aws-setup.md); the job's other tasks do share it.
data "aws_iam_policy_document" "writer" {
  statement {
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.backups.arn}/${local.backup_prefix}*"]
  }
}

resource "aws_iam_role" "writer" {
  name                 = "${var.name_prefix}-writer"
  path                 = local.runtime_path
  assume_role_policy   = data.aws_iam_policy_document.writer_trust.json
  max_session_duration = 3600
  permissions_boundary = aws_iam_policy.runtime_boundary.arn
}

resource "aws_iam_role_policy" "writer" {
  name   = "put-backups"
  role   = aws_iam_role.writer.id
  policy = data.aws_iam_policy_document.writer.json
}
