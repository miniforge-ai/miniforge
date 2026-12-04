<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: bind sibling storage proofs to the retained scratch directory

## Overview

Keep both sides of the storage handshake on the same directory inode after ancestor replacement.
This is the bounded foundation for #2603 finding4795808478 and qualification in #2555.

## Layer and dependencies

Infrastructure foundation on main, after #2587 and #2596.
No qualified-root capability or workload execution is introduced.
The concrete next consumer is the fixed qualification runner in #2603.

## Changes in detail

Use one native launcher with an allowlist of two installed storage-proof entrypoints.
It opens without following the final symlink and verifies device/inode.
It changes cwd, then executes the selected installed runtime.
The sibling uses relative publication and lock paths, including publication after the handoff.
Its inherited environment is cleared, retaining only an explicit host UTF-8 locale.
This preserves Unicode native filenames without admitting interpreter options.
Finite lock limits are encoded independently of host printer settings.

Separate relative publication confirmation from ordinary absolute ancestry forcing.
Existing public publication arities retain their absolute confirmation behavior.
The generic lock probe remains a disposable primitive check, not persistence qualification.

## Testing plan

Pause the host only after the real sibling initializes, publishes, and confirms exclusion.
Replace its ancestor, then require real lock handoff, sibling publication, and cleanup on the retained inode.
Exercise both Java 21 products, source Babashka, and a fresh isolated package serially.
Deliberately omit native cwd binding or restore an absolute sibling root to prove the regression detects each fault.
Run the complete native packet, component tests, strict lint, inferred strata, and Poly check.

The native packet passed 77 tests/335 assertions in each of the four runtime contexts.
Both Java products passed all 43 component tests/270 assertions.
Both deliberate faults produced one intended assertion failure and zero errors in each context.
The live sibling itself is never mocked; its initialization and first publication precede the replacement barrier.

Full review additionally requested a distinct prelaunch substitution regression.
Capture A's real identity, rename it, create B at its pathname, then launch with a valid acknowledgement.
Require native refusal status 64 and no identity receipt before the installed proof can execute.
The updated native packet passed 78 tests/338 assertions in all four contexts.
Removing only the expected-identity comparison produced two intended failures and zero errors in each.
All three changed namespace examples also executed in all four contexts.

After composing main, CI exposed an unrelated OCI output-test assumption.
The JVM may close inherited pipes when their parent exits, while Babashka may retain them.
Move that slow filesystem/process case to project integration coverage.
Require bounded native return and the exact completed result or a timeout that discards output.
A separate deterministic stalled-capture case always requires timeout and discarded output.
Both JVM products pass the remaining 72 OCI unit tests/247 assertions.
All three new integration tests pass in all four runtime contexts.
Omitting the capture wait produces six intended failures and zero errors in each context.
Both changed integration namespace examples also execute in each context.
No production OCI or storage behavior changes in this gate repair.

The next automatic review identified dropped trailing empty classpath entries.
Preserve each empty entry as the original cwd before the native process changes directories.
Peer fixtures now use that same normalization instead of duplicating it.
The combined native packet passes 85 tests/374 assertions in every runtime context.
Dropping trailing entries again causes three intended failures and zero errors in each context.
Both JVM products also load an actual cwd-only resource after relocating the subprocess cwd.

## Deployment plan

Only local disposable proof processes and scratch files change.
No infrastructure actions, permanent policy changes, recovery authority, or full-stop dispatch are added.

## Related issues/PRs

Supports #2603, #2555, and downstream #2530.

## Checklist

- [x] Implementation and real hot-sibling regression; strict lint and strata clean.
- [x] Cross-runtime proof and deliberate fault controls.
- [x] Owner adversarial standards review.
- [x] Bounded signed commits.
- [ ] Current-head CI, settled automatic review, one green full review, and normal merge.
