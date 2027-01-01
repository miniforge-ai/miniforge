<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(release-executor) — Check the generated PR document date

## Overview

Verify the full date, title slug and extension of the generated filename.
The previous assertion expired at the start of 2027.

## Motivation

CI on main failed the release pipeline test after midnight UTC.
The release executor produced the correct date.

## Changes in Detail

Read the local calendar date immediately before and after generation.
Accept an exact filename from either date so the test also works across
midnight. Keep the slug, extension and missing-title checks.

## Testing Plan

Reproduce the failure in UTC on January 1, 2027. Run the same suite
in UTC and Pacific time while the dates differ. Run the project suite.

## Deployment Plan

Only the test changes. No deployment or release is needed. Revert
the test change to roll back.

## Related Issues/PRs

See the [failed main run](https://github.com/miniforge-ai/miniforge/actions/runs/53072109096/job/164341997687).

## Checklist

- [x] Compare the complete filename.
- [x] Preserve the existing release behavior.
