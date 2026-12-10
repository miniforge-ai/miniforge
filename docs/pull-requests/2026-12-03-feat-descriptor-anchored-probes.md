<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: anchor disposable storage probes to retained directory identity

## Overview

Provide a bounded, fixed-program local probe runner for qualification in #2555.
Pinning a root does not bind pathname-based probe I/O to that inode.

## Layer and dependencies

Infrastructure foundation after codec #2575 and integration-test placement #2587.
The next consumer is PR #2555: its root qualification runs this probe once both merge.
PR #2530 calls neither this runner nor the qualified handles from PR #2555 yet.
This class-1 trusted-host boundary does not accept arbitrary workload commands.

## Motivation

An admitted root can be substituted during probes and restored before confirmation.
Qualification must not accept a retained root that was never tested.

## Changes in Detail

Use an identity-checked directory descriptor as the probe process working directory.
Only packaged probe entrypoints and explicitly selected installed runtimes execute.
Probes use relative scratch paths; sibling runtime exclusion remains mandatory.
Keep the existing read-only directory-pin helper unchanged.
Bound execution and cleanup; refuse uncertain outcomes or unconfirmed termination.

The generic checker proves only disposable publication and lock primitives.
The separate qualifying checker always includes the explicitly selected native backing profile.
It verifies that profile inside the retained-directory child before publication and locks.
Unsupported profiles refuse; generic primitive success is not storage qualification.

## Testing Plan

Reproduce the after-admission A-to-B-to-A race on #2555 before integrating this runner.
Verify descriptor-bound relative I/O under directory replacement on JVM and Babashka.
Test mismatch refusal, disposable publication, cross-runtime locks, cleanup, and timeouts.
Check both JVM compositions, stock Babashka, and a fresh packaged CLI serially.

Before the current review fixes, the composed native packet passed 83 tests/347 assertions in each context.
Both JVM products passed all 44 component tests/282 assertions.
Request tests passed 2/17 and runtime-selection tests passed 1/4 in both Babashka contexts.
Nineteen exact namespace examples passed in each context, including a hot-runtime path swap.
The local harness separately requires an actual retained-directory qualified-host positive in each context.
Generic hosted checks also exercise correct refusal on unsupported backing stores.

Eight deliberate faults produced these assertion failures in every context, always with zero errors:

| Fault | Failures |
| --- | --- |
| Omitted native cwd binding | 4 |
| Leaked host printer bindings | 2 |
| Omitted request validation | 8 |
| Omitted budget validation | 5 |
| Invoked unknown native image as JVM | 3 |
| Omitted native cleanup | 1 |
| Dropped required qualification profile | 1 |
| Used absolute directory confirmation | 1 |

The timeout fixture still reaps its worker after the deliberate cleanup fault.
Strict lint reported zero errors/warnings; inferred strata and Poly check passed.
Only the supported installed runtime dialect executes; other native images refuse without being treated as JVMs.

## Review integration

The real sibling directory-binding fix is separated into prerequisite #2606.
This runner consumes its merged shared launcher and restricted UTF-8 environment.

Linux mount-profile metadata now resolves relative roots through the kernel cwd link.
Publication and lock I/O remain relative to the held directory.
A dedicated NIO reader avoids `FileInputStream.available` on the process mount table.
The supported-XFS fixture and reader checks passed 10 tests/41 assertions in each local runtime context.
Omitting relative mount resolution produced two intended failures and zero errors in each context.
Those checks include actual UTF-8 file reads on this Mac, not certification of a live Linux mount.
The real `/proc` read additionally runs in Linux CI.
The assembled shared-launcher runner passed 84 native tests/352 assertions in each context.
Both JVM products passed 48 component/reader tests with 291 assertions.
The common Babashka suites passed 14 tests/67 assertions in both contexts.
All 33 exact namespace examples executed in every context (132 namespace records).
Each context also passed the mandatory real retained-directory qualified-host positive.
All eight earlier fault controls retained their expected failure counts, with zero errors.
Two additional controls detected omitted relative mount resolution (two failures) and omitted
UTF-8 environment policy (four failures), each with zero errors in every context.

Production and fixture consumers now use the shared retained-runtime launcher/environment.
The unused original native launcher was removed after tracing all consumers.
Current-head CI remains required after the prerequisite's actual squash is composed.

The actual #2606 squash is now composed, preserving its classpath and OCI test fixes.
The final native packet passed 93 tests/393 assertions in all four runtime contexts.
The adversarial pass consolidated duplicated neutral EDN printing across both storage launchers.
The changed printer fault still causes two intended failures and zero errors in every context.
All four changed namespace examples execute in every context.
Earlier merges on this branch also rewrote fifteen other PRs' documents.
Those rewrites are now reverted; this PR changes only its own document.

Linux CI on the previous head ran the anchored-probe, Linux mount-table and relative-publication
integration namespaces in the project integration step, with zero failures and errors.
The hosted runner's storage does not match a supported profile, so qualification refuses there.
The qualified-host positive runs only in the local retained-directory harness.

After merging main, the file-durability component suite passed 49 tests/295 assertions on macOS.
The file-durability project integration namespaces passed 87 tests/361 assertions.

### Bare-metal Linux XFS qualification

On 2026-12-09, a clean checkout of `8fa85b68b8ddb422cf081c7f09accbf35078b397`
passed the native packet on writable XFS on a directly attached SATA/AHCI drive.
The host detector reported no virtualization.
Both Java 21 products and source Babashka ran serially.
Each passed 20 tests and 74 assertions, with no failures or errors.

Each run required the production observer to select `:linux-block-posix` on XFS.
It also required the retained worker to qualify that profile.
An unsupported-store refusal could not pass this check.
The packet exercised retained peer locking, descriptor-relative publication after path
replacement, and the real Linux mount-table reader.
The harness exited successfully and left the approved scratch directory and checkout clean.
The runner and native test sources are unchanged from the tested commit.
This does not qualify other filesystems or prove end-to-end durable run recovery.

## Deployment Plan

Local qualification probes only. No workload execution or live infrastructure actions.
No permanent policy apply, recovery authority, or full-stop enforcement is added.

## Related Issues/PRs

Foundation for review finding 4793860321 on PR #2555; that branch now merges this one.
PR #2530 does not call this runner.

## Checklist

- [x] Final composed cross-runtime proofs and fault controls.
- [x] Actual post-hook standards and adversarial owner review.
- [ ] Bounded signed commits, current-head CI and settled automatic/full reviews.
