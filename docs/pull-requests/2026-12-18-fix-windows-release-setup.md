<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): Bound Windows preview setup

## Layer

Release infrastructure. Depends on #3081, already on main.

## Overview

Install the pinned Windows executables directly. Limit setup to five minutes and the entire preview job to fifteen.

## Motivation

[Release #30](https://github.com/miniforge-ai/miniforge/actions/runs/50395917993/job/155485919717)
spent over two hours in setup. The last messages reported failures saving both tool caches.
Publication waits for the preview to finish even though a failed preview is allowed.

## Changes in Detail

- Download the Babashka and deps.clj ZIPs with bounded retries. Check both SHA-256 files before using the executables.
- Keep the clojure.exe and clj.exe aliases required by Java ProcessBuilder. Drop the unused PowerShell module.
- Preserve the macOS and Linux success requirement and the successful Windows upload requirement for Scoop.

## Testing Plan

The release regression test failed five assertions before the fix. Run the release gate and DateVer suites,
then check the next automatic release for a Windows smoke test, ZIP, checksum and Scoop dispatch.

## Deployment Plan

The next green main release uses the new setup. Revert this change if the new download path fails.

## Related Issues/PRs

See #3081 and [release run 50395917993](https://github.com/miniforge-ai/miniforge/actions/runs/50395917993).

## Checklist

- [x] Verified the pinned versions have Windows archives and checksum assets.
- [x] Ran both release test suites and YAML lint locally.
- [ ] Verify the new setup on a hosted Windows release runner.
