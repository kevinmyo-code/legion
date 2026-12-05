# ADR 0106: the off-cloud backup slice. Nothing here is required to run LEGION; a clone with no AWS
# account never reads this folder. docs/aws-setup.md is the order to apply it in.

terraform {
  # 1.10 is the first with S3-native state locking (use_lockfile), so no DynamoDB table.
  required_version = ">= 1.10"

  required_providers {
    # Exact pins stand in for a committed .terraform.lock.hcl until the first init writes one.
    aws = {
      source  = "hashicorp/aws"
      version = "6.75.0"
    }
    archive = {
      source  = "hashicorp/archive"
      version = "2.8.1"
    }
  }

  # Partial configuration: bucket, key, region and use_lockfile come from `terraform init
  # -backend-config=...` (docs/aws-setup.md, .github/workflows/aws.yml), so no account value is
  # committed.
  backend "s3" {}
}
