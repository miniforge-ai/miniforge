<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): verify scoped artifact downloads

## Overview

Part of #2508. Read the bytes of an authorized artifact through the same
run-scoped evidence provider that serves its metadata.

## Motivation

Artifact downloads must match the immutable reference the caller was
authorized to read.

## Changes in Detail

- Bound the download by the configured deployment limit before requesting bytes.
- Recheck run access, require the reader's exact artifact ID, and verify the byte
  count and SHA-256 digest. Return a snapshot of the verified bytes.

## Testing Plan

Run the job-service tests. Check scope, size, digest, and snapshot verification
using the fictional evidence reader.

## Deployment Plan

Set the content limit and implement the provider's artifact-content operation
to enable downloads. The HTTP base will serve verified bytes as attachments.
