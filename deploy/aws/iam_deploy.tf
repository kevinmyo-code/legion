# How GitHub Actions deploys this folder, with no AWS key stored anywhere: the repository's
# workflow presents its GitHub OIDC token and assumes one of two roles.
#
#   plan  - read-only, for pull requests and dispatched plans. Plans run with -lock=false.
#   apply - dispatched runs on the apply branch only, and it can change the slice's own resources
#           and nothing else: it cannot change itself, the plan role, the OIDC provider or the
#           permissions boundary (all under deploy_path, read-only to it), and every role it may
#           create or edit must carry that boundary, which caps it at what the slice needs.
#
# The first apply cannot use these roles, because they do not exist yet: it runs from the owner's
# laptop with admin credentials (docs/aws-setup.md step 6). So does any later change to this file.

resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

# The ceiling for every role the slice runs on. A role the apply role creates without it is refused.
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
      variable = "token.actions.githubusercontent.com:sub"
      values = [
        "repo:${var.github_repository}:pull_request",
        "repo:${var.github_repository}:ref:refs/heads/${var.github_apply_branch}",
      ]
    }
  }
}

data "aws_iam_policy_document" "github_apply_trust" {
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
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:${var.github_repository}:ref:refs/heads/${var.github_apply_branch}"]
    }
  }
}

# Shared by both deploy roles: neither may read a backup, delete one, or lift its retention.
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
  statement {
    sid       = "NeverDropABoundary"
    effect    = "Deny"
    actions   = ["iam:DeleteRolePermissionsBoundary"]
    resources = ["*"]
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

data "aws_iam_policy_document" "github_apply" {
  source_policy_documents = [data.aws_iam_policy_document.never_touch_backups.json]

  statement {
    sid       = "StateList"
    actions   = ["s3:ListBucket"]
    resources = ["arn:aws:s3:::${var.state_bucket}"]
  }
  statement {
    sid       = "StateObjects"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"]
    resources = ["arn:aws:s3:::${var.state_bucket}/legion/*"]
  }
  statement {
    sid       = "BackupBucketSettings"
    actions   = ["s3:*"]
    resources = ["arn:aws:s3:::${local.bucket}"]
  }
  statement {
    sid       = "Checker"
    actions   = ["lambda:*"]
    resources = ["arn:aws:lambda:${var.aws_region}:${local.account_id}:function:${var.name_prefix}-*"]
  }
  statement {
    sid       = "Schedule"
    actions   = ["scheduler:*"]
    resources = ["arn:aws:scheduler:${var.aws_region}:${local.account_id}:schedule/default/${var.name_prefix}-*"]
  }
  statement {
    sid     = "LogsAndAlarms"
    actions = ["logs:*", "cloudwatch:*", "sns:*"]
    resources = [
      "arn:aws:logs:${var.aws_region}:${local.account_id}:log-group:/aws/lambda/${var.name_prefix}-*",
      "arn:aws:cloudwatch:${var.aws_region}:${local.account_id}:alarm:${var.name_prefix}-*",
      "arn:aws:sns:${var.aws_region}:${local.account_id}:${var.name_prefix}-*",
    ]
  }
  statement {
    sid       = "DescribeOnlyAcceptsStar"
    actions   = ["logs:DescribeLogGroups", "cloudwatch:DescribeAlarms"]
    resources = ["*"]
  }
  statement {
    sid       = "Budget"
    actions   = ["budgets:*"]
    resources = ["arn:aws:budgets::${local.account_id}:budget/${var.name_prefix}-*"]
  }
  statement {
    sid = "RuntimeRolesCarryTheBoundary"
    actions = [
      "iam:CreateRole",
      "iam:PutRolePermissionsBoundary",
      "iam:PutRolePolicy",
      "iam:AttachRolePolicy",
    ]
    resources = ["arn:aws:iam::${local.account_id}:role${local.runtime_path}*"]
    condition {
      test     = "StringEquals"
      variable = "iam:PermissionsBoundary"
      values   = [aws_iam_policy.runtime_boundary.arn]
    }
  }
  statement {
    sid = "RuntimeRolesOtherwise"
    actions = [
      "iam:GetRole",
      "iam:UpdateRole",
      "iam:UpdateAssumeRolePolicy",
      "iam:TagRole",
      "iam:UntagRole",
      "iam:ListRolePolicies",
      "iam:ListAttachedRolePolicies",
      "iam:ListInstanceProfilesForRole",
      "iam:GetRolePolicy",
      "iam:DeleteRolePolicy",
      "iam:DetachRolePolicy",
      "iam:DeleteRole",
    ]
    resources = ["arn:aws:iam::${local.account_id}:role${local.runtime_path}*"]
  }
  statement {
    sid       = "PassRuntimeRoles"
    actions   = ["iam:PassRole"]
    resources = ["arn:aws:iam::${local.account_id}:role${local.runtime_path}*"]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["lambda.amazonaws.com", "scheduler.amazonaws.com"]
    }
  }
  statement {
    sid = "ReadTheDeployLayer"
    actions = [
      "iam:GetRole",
      "iam:ListRolePolicies",
      "iam:ListAttachedRolePolicies",
      "iam:GetRolePolicy",
      "iam:GetPolicy",
      "iam:GetPolicyVersion",
      "iam:ListPolicyVersions",
      "iam:GetOpenIDConnectProvider",
    ]
    resources = [
      "arn:aws:iam::${local.account_id}:role${local.deploy_path}*",
      "arn:aws:iam::${local.account_id}:policy${local.deploy_path}*",
      aws_iam_openid_connect_provider.github.arn,
    ]
  }
}

resource "aws_iam_role" "github_apply" {
  name                 = "${var.name_prefix}-apply"
  path                 = local.deploy_path
  assume_role_policy   = data.aws_iam_policy_document.github_apply_trust.json
  max_session_duration = 3600
}

resource "aws_iam_role_policy" "github_apply" {
  name   = "apply-the-slice"
  role   = aws_iam_role.github_apply.id
  policy = data.aws_iam_policy_document.github_apply.json
}
