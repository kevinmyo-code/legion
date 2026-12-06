# The checker: once a day EventBridge Scheduler runs a small Lambda that finds the newest copy,
# checks its age, its size and that it is age-encrypted, and reports BackupOk as a metric
# (monitoring.tf alarms on it). It moves no data.

data "archive_file" "checker" {
  type        = "zip"
  source_file = "${path.module}/lambda/backup_check/handler.py"
  output_path = "${path.module}/.build/backup_check.zip"
}

resource "aws_cloudwatch_log_group" "checker" {
  name              = "/aws/lambda/${local.checker_name}"
  retention_in_days = 30
}

data "aws_iam_policy_document" "lambda_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["lambda.amazonaws.com"]
    }
  }
}

# List under the prefix, read the newest object's first 64 bytes, write its own log. GetObject
# stays because the header check needs those bytes (a ranged GET; HeadObject cannot say whether a
# file is age-encrypted). It can only ever read ciphertext: the age key is not in AWS. The metric
# goes out as an Embedded Metric Format log line, so no cloudwatch:PutMetricData.
data "aws_iam_policy_document" "checker" {
  statement {
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.backups.arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["${local.backup_prefix}*"]
    }
  }
  statement {
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.backups.arn}/${local.backup_prefix}*"]
  }
  statement {
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["${aws_cloudwatch_log_group.checker.arn}:*"]
  }
}

resource "aws_iam_role" "checker" {
  name                 = local.checker_name
  path                 = local.runtime_path
  assume_role_policy   = data.aws_iam_policy_document.lambda_trust.json
  permissions_boundary = aws_iam_policy.runtime_boundary.arn
}

resource "aws_iam_role_policy" "checker" {
  name   = "check-backups"
  role   = aws_iam_role.checker.id
  policy = data.aws_iam_policy_document.checker.json
}

resource "aws_lambda_function" "checker" {
  function_name    = local.checker_name
  role             = aws_iam_role.checker.arn
  runtime          = "python3.13"
  architectures    = ["arm64"]
  handler          = "handler.handler"
  filename         = data.archive_file.checker.output_path
  source_code_hash = data.archive_file.checker.output_base64sha256
  memory_size      = 128
  timeout          = 30

  environment {
    variables = {
      BACKUP_BUCKET        = aws_s3_bucket.backups.id
      BACKUP_PREFIX        = local.backup_prefix
      MAX_BACKUP_AGE_HOURS = tostring(var.max_backup_age_hours)
      MIN_BACKUP_BYTES     = tostring(var.min_backup_bytes)
      METRIC_NAMESPACE     = "LEGION/Backup"
    }
  }

  depends_on = [aws_cloudwatch_log_group.checker, aws_iam_role_policy.checker]
}

data "aws_iam_policy_document" "scheduler_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
  }
}

data "aws_iam_policy_document" "scheduler" {
  statement {
    actions   = ["lambda:InvokeFunction"]
    resources = [aws_lambda_function.checker.arn]
  }
}

resource "aws_iam_role" "scheduler" {
  name                 = "${var.name_prefix}-scheduler"
  path                 = local.runtime_path
  assume_role_policy   = data.aws_iam_policy_document.scheduler_trust.json
  permissions_boundary = aws_iam_policy.runtime_boundary.arn
}

resource "aws_iam_role_policy" "scheduler" {
  name   = "invoke-checker"
  role   = aws_iam_role.scheduler.id
  policy = data.aws_iam_policy_document.scheduler.json
}

resource "aws_scheduler_schedule" "checker" {
  name                         = "${var.name_prefix}-daily-check"
  schedule_expression          = "cron(0 12 * * ? *)"
  schedule_expression_timezone = "UTC"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = aws_lambda_function.checker.arn
    role_arn = aws_iam_role.scheduler.arn

    retry_policy {
      maximum_retry_attempts = 2
    }
  }
}
