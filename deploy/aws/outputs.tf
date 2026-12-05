# What the engine needs (deploy/cloudrun/.env, ADR 0106) and what the workflow needs.

output "engine_env" {
  description = "Three of the four engine settings. LEGION_BACKUP_AGE_RECIPIENT is the household's own age public key."
  value = {
    LEGION_BACKUP_S3_BUCKET   = aws_s3_bucket.backups.id
    LEGION_BACKUP_S3_REGION   = var.aws_region
    LEGION_BACKUP_S3_ROLE_ARN = aws_iam_role.writer.arn
  }
}

output "github_plan_role_arn" {
  value = aws_iam_role.github_plan.arn
}

output "github_apply_role_arn" {
  value = aws_iam_role.github_apply.arn
}

output "alarm_name" {
  value = aws_cloudwatch_metric_alarm.backup_missing.alarm_name
}
