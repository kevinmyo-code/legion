# The bucket the monthly dump's encrypted copy lands in. The engine encrypts with age before it
# sends (server/ingest/offsite.py), so S3's own encryption below is a second layer, not the one
# that keeps AWS from reading the data.

resource "aws_s3_bucket" "backups" {
  bucket = local.bucket

  # Object Lock can only be switched on here, at creation. Versioning comes with it.
  object_lock_enabled = true
  force_destroy       = false
}

resource "aws_s3_bucket_ownership_controls" "backups" {
  bucket = aws_s3_bucket.backups.id
  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "backups" {
  bucket                  = aws_s3_bucket.backups.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_versioning" "backups" {
  bucket = aws_s3_bucket.backups.id
  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "backups" {
  bucket = aws_s3_bucket.backups.id
  rule {
    # SSE-S3: no charge. A customer-managed KMS key would cost more than the rest of the slice.
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# GOVERNANCE mode: no role in this slice holds s3:BypassGovernanceRetention, so nothing here can
# delete or shorten a version inside the window. The account's admin still can, which is the
# point of GOVERNANCE over COMPLIANCE while the slice is new (ADR 0106, open questions).
resource "aws_s3_bucket_object_lock_configuration" "backups" {
  bucket = aws_s3_bucket.backups.id
  rule {
    default_retention {
      mode = "GOVERNANCE"
      days = var.object_lock_days
    }
  }
  depends_on = [aws_s3_bucket_versioning.backups]
}

resource "aws_s3_bucket_lifecycle_configuration" "backups" {
  bucket = aws_s3_bucket.backups.id

  rule {
    id     = "age-out-monthly-copies"
    status = "Enabled"
    filter {
      prefix = local.backup_prefix
    }

    transition {
      days          = var.glacier_ir_after_days
      storage_class = "GLACIER_IR"
    }

    # A copy is current for expire_after_days, then kept as a noncurrent version for as long
    # again, so about a year in all. Noncurrent never lives shorter than current: a version made
    # noncurrent early (only an admin could, since writes may not replace) still lives that long.
    expiration {
      days = var.expire_after_days
    }
    noncurrent_version_expiration {
      noncurrent_days = var.expire_after_days
    }
  }

  rule {
    id     = "clean-up"
    status = "Enabled"
    filter {}

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
    expiration {
      expired_object_delete_marker = true
    }
  }

  depends_on = [aws_s3_bucket_versioning.backups]
}

data "aws_iam_policy_document" "bucket" {
  statement {
    sid     = "DenyPlainHttp"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      aws_s3_bucket.backups.arn,
      "${aws_s3_bucket.backups.arn}/*",
    ]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }

  # A write may never replace an object: every PutObject must carry If-None-Match, so S3 refuses
  # one to a key that exists (S3 User Guide, "Enforce conditional writes", read 2026-12-05).
  # CreateMultipartUpload and UploadPart cannot carry the header, so this also refuses multipart
  # uploads; the engine sends one PUT (up to 5 GB), and copies (CopyObject) are refused too.
  statement {
    sid       = "DenyWritesThatCouldReplace"
    effect    = "Deny"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.backups.arn}/*"]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "Null"
      variable = "s3:if-none-match"
      values   = ["true"]
    }
  }

  # STANDARD only on write. The lifecycle rule moves copies to Glacier IR itself; a writer
  # choosing a class could pick one the checker cannot read or one with a long minimum charge.
  # A PUT with no storage-class header is refused too: IfExists makes a missing key match, so this
  # Deny applies. It fails closed, and the engine always sends STANDARD (offsite.py STORAGE_CLASS).
  statement {
    sid       = "DenyStorageClassesOtherThanStandard"
    effect    = "Deny"
    actions   = ["s3:PutObject"]
    resources = ["${aws_s3_bucket.backups.arn}/*"]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "StringNotEqualsIfExists"
      variable = "s3:x-amz-storage-class"
      values   = ["STANDARD"]
    }
  }

  statement {
    sid           = "DenyWritesOutsideThePrefix"
    effect        = "Deny"
    actions       = ["s3:PutObject"]
    not_resources = ["${aws_s3_bucket.backups.arn}/${local.backup_prefix}*"]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
  }
}

resource "aws_s3_bucket_policy" "backups" {
  bucket     = aws_s3_bucket.backups.id
  policy     = data.aws_iam_policy_document.bucket.json
  depends_on = [aws_s3_bucket_public_access_block.backups]
}

# Every bucket in the account, present and future, refuses public access, not only this one.
resource "aws_s3_account_public_access_block" "account" {
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}
