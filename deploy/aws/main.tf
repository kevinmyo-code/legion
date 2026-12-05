provider "aws" {
  region = var.aws_region

  default_tags {
    tags = {
      project    = "legion"
      slice      = "offsite-backup"
      managed_by = "terraform"
      adr        = "0106"
    }
  }
}

data "aws_caller_identity" "current" {}

locals {
  account_id = data.aws_caller_identity.current.account_id
  bucket     = "${var.name_prefix}-${local.account_id}-${var.aws_region}"

  # Every object the engine writes lives under this prefix (server/ingest/offsite.py KEY_PREFIX).
  backup_prefix = "legion/"

  # The audience of the Google ID token the engine presents. Must equal GOOGLE_AUDIENCE in
  # server/ingest/offsite.py.
  google_audience = "legion-backup-s3"

  # Roles the slice runs on (writer, checker, scheduler) live under one path and carry the
  # boundary below; the deploy roles live under another, which the apply role may read but
  # never change (iam_deploy.tf).
  runtime_path = "/${var.name_prefix}/"
  deploy_path  = "/legion-deploy/"

  checker_name = "${var.name_prefix}-check"
}
