variable "aws_region" {
  description = "Region for the bucket and everything beside it. The engine's database (Supabase) runs in AWS us-east-1, so the default is a different region."
  type        = string
  default     = "us-east-2"
}

variable "name_prefix" {
  description = "Prefix of every resource name. The deploy roles' permissions are scoped to it."
  type        = string
  default     = "legion-backup"
}

variable "state_bucket" {
  description = "The Terraform state bucket made by hand in docs/aws-setup.md step 5."
  type        = string
}

variable "google_service_account_unique_id" {
  description = "Numeric uniqueId of the DEDICATED Google service account the worker job runs as (docs/aws-setup.md, 'Give the worker job its own Google identity'), never the default compute account, which the web service also runs as. Read with: gcloud iam service-accounts describe legion-worker@<project>.iam.gserviceaccount.com --format='value(uniqueId)'. The only identity that may write a backup. Not a credential; sensitive so a plan prints it as (sensitive value)."
  type        = string
  sensitive   = true

  validation {
    condition     = can(regex("^[0-9]{10,30}$", var.google_service_account_unique_id))
    error_message = "A service account uniqueId is digits only (not its email)."
  }
}

variable "github_repository" {
  description = "owner/name of the repository whose aws.yml may plan. The workflow passes its own."
  type        = string
}

variable "github_repository_id" {
  description = "The repository's immutable numeric id (gh api repos/<owner>/<repo> --jq .id). The plan role trusts this id, so a renamed or re-created repository of the same name gets nothing. The workflow passes its own."
  type        = string

  validation {
    condition     = can(regex("^[0-9]+$", var.github_repository_id))
    error_message = "A repository id is digits only (not owner/name)."
  }
}

variable "alert_email" {
  description = "Where the missing-backup alarm and the budget alerts go. Never committed; sensitive so a plan prints it as (sensitive value)."
  type        = string
  sensitive   = true
}

variable "monthly_budget_usd" {
  description = "AWS Budgets monthly limit in USD. Alerts at 20 percent actual and 100 percent forecast."
  type        = number
  default     = 5
}

variable "max_backup_age_hours" {
  description = "Alarm when the newest copy is older than this. The dump is monthly, so 34 days: a 31-day month plus three days of retries."
  type        = number
  default     = 816
}

variable "min_backup_bytes" {
  description = "Alarm when the newest copy is smaller than this. The December 2026 dump was about 56 MB."
  type        = number
  default     = 5000000
}

variable "object_lock_days" {
  description = "GOVERNANCE-mode retention on every object version: covers the newest monthly copy at all times."
  type        = number
  default     = 35
}

variable "glacier_ir_after_days" {
  description = "Move a copy to Glacier Instant Retrieval after this many days (still readable in milliseconds)."
  type        = number
  default     = 30
}

variable "expire_after_days" {
  description = "A copy is current this many days, then kept as a noncurrent version as many again: 183 keeps each copy about a year, twelve monthly copies, the same as the Drive copy. One number for both, so a noncurrent version never lives shorter than a current one."
  type        = number
  default     = 183

  validation {
    condition     = var.expire_after_days > var.glacier_ir_after_days && var.expire_after_days >= var.object_lock_days
    error_message = "A copy must outlive its Glacier IR transition and its Object Lock window."
  }
}
