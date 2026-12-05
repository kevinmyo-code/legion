# Alarms reach a person by email: the missing-backup alarm through SNS, the budget directly.
# Both email subscriptions need one confirmation click (docs/aws-setup.md step 8).

resource "aws_sns_topic" "alerts" {
  name = "${var.name_prefix}-alerts"
}

resource "aws_sns_topic_subscription" "alerts_email" {
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

# BackupOk is 1 when the newest copy is fresh, big enough and encrypted. Missing data (the checker
# did not run, or failed before reporting) counts as breaching; with a one-day period CloudWatch
# may still read the previous day's point for a while, so expect that alarm within about two days.
resource "aws_cloudwatch_metric_alarm" "backup_missing" {
  alarm_name          = "${var.name_prefix}-missing"
  alarm_description   = "No fresh, encrypted LEGION backup copy in S3 (ADR 0106). Runbook: docs/aws-backup-restore.md"
  namespace           = "LEGION/Backup"
  metric_name         = "BackupOk"
  dimensions          = { Bucket = aws_s3_bucket.backups.id }
  statistic           = "Minimum"
  period              = 86400
  evaluation_periods  = 1
  threshold           = 1
  comparison_operator = "LessThanThreshold"
  treat_missing_data  = "breaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

resource "aws_budgets_budget" "monthly" {
  name         = "${var.name_prefix}-monthly"
  budget_type  = "COST"
  limit_amount = format("%.2f", var.monthly_budget_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  # Gross cost: a new account's credits would otherwise net the spend to $0 and the alerts would
  # stay silent while real usage grew.
  cost_types {
    include_credit = false
    include_refund = false
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 20
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.alert_email]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 100
    threshold_type             = "PERCENTAGE"
    notification_type          = "FORECASTED"
    subscriber_email_addresses = [var.alert_email]
  }
}
