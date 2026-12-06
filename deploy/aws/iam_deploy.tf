# How GitHub Actions sees this folder, with no AWS key stored anywhere: the repository's workflow
# presents its GitHub OIDC token and assumes ONE read-only role, to plan.
#
# There is no apply role in v1. Every apply runs from the owner's laptop with his IAM Identity
# Center login (docs/aws-setup.md), so no workflow, branch or pull request can change the account.

resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

# The ceiling for every role the slice runs on (writer, checker, scheduler): even an edit to one
# of their policies cannot give it more than this.
data "aws_iam_policy_document" "runtime_boundary" {
  statement {
    sid       = "BackupObjects"
    actions   = ["s3:PutObject", "s3:GetObject"]
    resources = ["arn:aws:s3:::${local.bucket}/${local.backup_prefix}*"]
  }
  statement {
    sid       = "BackupListing"
    actions   = ["s3:ListBucket"]
    resources = ["arn:aws:s3:::${local.bucket}"]
  }
  statement {
    sid       = "OwnLogs"
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["arn:aws:logs:${var.aws_region}:${local.account_id}:log-group:/aws/lambda/${var.name_prefix}-*"]
  }
  statement {
    sid       = "InvokeChecker"
    actions   = ["lambda:InvokeFunction"]
    resources = ["arn:aws:lambda:${var.aws_region}:${local.account_id}:function:${var.name_prefix}-*"]
  }
}

resource "aws_iam_policy" "runtime_boundary" {
  name   = "${var.name_prefix}-boundary"
  path   = local.deploy_path
  policy = data.aws_iam_policy_document.runtime_boundary.json
}

# Trust: this repository by its immutable id (a renamed or re-created repository of the same name
# gets nothing), and this one workflow file, on a pull request or on dev. Not any workflow on dev.
# repository_id and job_workflow_ref are GitHub claims IAM accepts as condition keys in a trust
# policy (IAM condition keys reference, read 2026-12-05). A wrong value fails closed: the plan
# job is refused its role and nothing else changes.
data "aws_iam_policy_document" "github_plan_trust" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github.arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:repository_id"
      values   = [var.github_repository_id]
    }
    condition {
      test     = "StringLike"
      variable = "token.actions.githubusercontent.com:job_workflow_ref"
      values = [
        "${var.github_repository}/.github/workflows/aws.yml@refs/heads/dev",
        "${var.github_repository}/.github/workflows/aws.yml@refs/pull/*/merge",
      ]
    }
  }
}

# ReadOnlyAccess reads nearly everything; this takes back what a plan never needs.
data "aws_iam_policy_document" "never_touch_backups" {
  statement {
    sid    = "NeverTouchBackups"
    effect = "Deny"
    actions = [
      "s3:GetObject",
      "s3:GetObjectVersion",
      "s3:DeleteObject",
      "s3:DeleteObjectVersion",
      "s3:PutObjectRetention",
      "s3:PutObjectLegalHold",
      "s3:BypassGovernanceRetention",
    ]
    resources = ["arn:aws:s3:::${local.bucket}/*"]
  }
}

resource "aws_iam_role" "github_plan" {
  name                 = "${var.name_prefix}-plan"
  path                 = local.deploy_path
  assume_role_policy   = data.aws_iam_policy_document.github_plan_trust.json
  max_session_duration = 3600
}

resource "aws_iam_role_policy_attachment" "github_plan_read" {
  role       = aws_iam_role.github_plan.name
  policy_arn = "arn:aws:iam::aws:policy/ReadOnlyAccess"
}

resource "aws_iam_role_policy" "github_plan_deny" {
  name   = "never-touch-backups"
  role   = aws_iam_role.github_plan.id
  policy = data.aws_iam_policy_document.never_touch_backups.json
}
