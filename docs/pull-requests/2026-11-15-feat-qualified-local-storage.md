<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: qualify persistent local authority storage

## Overview

Qualify the local filesystem/runtime backend before binding a protected authority root.
POSIX permission support alone does not establish persistence or process-lock behavior.

## Approval record

On 2026-11-15 the operator approved a qualified persistent local-POSIX support
boundary, with fsync/atomic-publication and JVM/Babashka lock checks. Unknown,
network and volatile stores remain unsupported. Unqualified storage blocks durable
admission/restart; separately authorized containment retains its narrow outage exception.
This is implementation authority, not permission for live infrastructure actions
or a power-loss guarantee beyond the storage/runtime contract.

## Motivation

PR #2530's remaining BLUE finding requests independent storage/runtime qualification.
The approved boundary needs implementation and evidence, not an approval bypass.

## Changes in Detail

Foundation layer in file-durability; publication and ACL probes are in
merged PRs #2532 and #2533; read-only backend observations are separated into
merged PR #2552. This branch is based on main with those prerequisites included.
The internal API (surface class 1) requires a supported profile, an existing
canonical protected root, and the other runtime's absolute launcher and classpath.
There is no fallback based on POSIX permissions alone.
Qualification requires explicit finite pin, peer-lock and probe limits,
in separate pin, lock and probe sections of the host configuration.
After a read-only storage preflight, it captures native identity before acquiring
the directory pin and compares that identity with the authoritative observation
under the pin. The resulting opaque handle owns the pin for its entire lifetime.
The host must explicitly release it after all consumers finish; release is
idempotent, returns a specific acknowledgement, and permanently refuses further
resolution before filesystem observation. A closed handle cannot revive when
device/inode numbers are later reused.
Handle-type validation belongs to the public interface and a named schema;
the implementation trusts those inputs while checking current native liveness.
Access-control queries are followed by fresh device/inode checks before either
issuing a handle or resolving it.

The operator approved a read-only system-Perl descriptor helper to preserve
macOS support. Merged PR #2566 supplies it. Admission compares the helper's actual
held-descriptor identity with the pre-acquisition observation before transferring
ownership. An A→B→A swap that pins B while restoring the path to A refuses and
releases B. No pathname-only observation is accepted as descriptor identity.

The Linux profile requires an unambiguous writable single-device XFS mount with
recognized AHCI or PCIe-NVMe driver ancestry. The installed native detector must
report exact no-virtualization evidence. Unsafe flags and separate journal or
realtime devices are rejected. Missing or unknown evidence refuses. Ext4 remains deferred until positive
journal-topology evidence exists. Mount observation must match the kernel device
identity and visible parent chain; hidden and stacked mounts refuse.
macOS requires writable APFS, enabled volume
ownership, verified non-granting ACLs, and internal Apple Fabric backing.
Unknown or unsupported topology refuses. The host must configure storage
retained across restarts; workloads must not control the volume or its ownership.

The proof runs in a child process started by the native launcher from PR #2603.
The launcher opens the root without following links and compares its device and
inode with the pinned identity. Only on a match does the child run.
The child checks the storage profile, forced publication and peer locks,
using paths relative to that directory. If the path names another directory
during the proof, the child gets no permit and qualification refuses.
The lock check verifies mutual exclusion in both directions, then reacquires
the lock after clean peer exit. The opaque handle binds to one root and its device and inode.
Resolving the handle and attaching a direct child recheck macOS ACLs.
The kernel adoption is separate. No broker or effect authority is added.

The child reaches the parent only through its exit status: the launcher closes
stdout after the identity receipt, and stderr is discarded. When the lock check
cannot confirm that its native peer exited, it throws the unreaped-peer anomaly.
The child used to let that anomaly escape, so the runtime exited 1 and
qualification reported unqualified storage while a peer might still hold a lock
in the root. The child now exits with a separate status (3). Qualification then
returns unreaped-peer with `:durability/cleanup :unresolved` and the root path.
A child that times out, is killed or exits any other nonzero way still yields
unqualified-store. The retained scratch path and the primary failure stay in the
child. The non-qualification runner `check!` shares this code and returns the same anomaly.

## Testing Plan

Cover unknown and mismatched profiles, temporary and remote mount types,
ambiguous mount data, no peer proof, and root replacement. Test actual
JVM/Babashka peers and forced publication on disposable files. Bound native
storage metadata to a shared process/read deadline and a fixed output limit.

The prepared descriptor-helper composition passes 77 tests /
357 assertions in each Java 21 product, source Babashka and a fresh package.
The exact project integration alias passes 24 tests / 83 assertions. The same
native packet is wired into the hosted Darwin gate. Local positive checks
qualify and resolve a disposable APFS root, attach a protected child and release
the owned handle. Each runtime mode passes four assertions.
These are runtime/storage-contract checks, not power-loss certification or
proof that an unsupported hosted VM qualifies as persistent authority storage.
Positive qualification has been observed only on macOS APFS. No run has yet
qualified a Linux XFS root: CI's Linux hosts use ext4, which the profile refuses,
so they exercise only the refusal path. A Linux deployment stays unqualified
until a run on its own XFS volume records admission.

Seven lifetime fault controls produce 2 / 2 / 2 / 1 / 1 / 1 / 2 expected failures
and zero errors on Java 21 and Babashka. They cover before-pin identity binding,
actual descriptor identity binding,
failed-proof resource transfer, late pin closure, closed-before-I/O refusal,
current identity revalidation and native release. Qualification tests use real native
directory descriptors; their fixture independently releases every acquired pin,
including unexpected successes under fault injection. Root replacement is
checked both during qualification and throughout handle ownership.
The interface-admission regression catches misplaced validation with 13 failures
and zero errors before the fix. Bypassing the corrected admission produces the
same 13 expected failures and zero errors on Java 21 and Babashka.
The ACL-query replacement regressions reproduce three failures and zero errors
before the fix and pass 2 tests / 5 assertions afterward. Disabling the post-query
identity check reproduces those failures on Java 21 and Babashka.
Eleven exact qualification namespace examples pass in both runtimes.
The real native-descriptor ABA regression produces two failures and zero errors
before the binding guard, then passes with refusal and native lease release.

Merged PR #2563 supplies the shared resource-transfer failure-priority fix;
the composed packet retains its fatal/interruption and cleanup-provenance
regressions. Repeat proof if dependency resolution changes source. No current-head
review or merge gate is waived by these local results.

The counts above were recorded before the descriptor-bound proof.
After it, on macOS with Java 21, the file-durability component suite passed
50 tests/308 assertions. The file-durability project integration namespaces
passed 109 tests/433 assertions, with zero failures and errors.
The new after-admission swap regression replaces the root after the observation
under the pin and restores it before confirmation. It requires refusal, no child
permit and pin release. With the old pathname proof swapped back in, the old code
issues a handle and the regression fails 2 assertions (refusal and pin release)
with zero errors.

The unresolved-cleanup regression has two parts. In process, the child maps a
thrown unreaped-peer anomaly to status 3, a false lock proof to 1 and a full proof
to 0. Through `qualify-local-root!`, a stub child that sends the pinned identity
receipt and exits 3 yields unreaped-peer with the root path; one that exits 1
still yields unqualified-store. Removing the child's catch fails the first part
with one error. Removing the parent's status branch, or restoring the old boolean
proof check in qualification, fails the second with 2 assertions.
After the fix, on macOS with Java 21, the file-durability namespaces pass
161 tests/747 assertions, with zero failures and errors (159 tests/741 assertions before).

## Deployment Plan

Host-only opt-in with trusted, installed launchers and a persistent root.
Requalify after a controller restart. No cluster access, runtime shutdown,
experiments or credential actions.
The dependency chain #2560 → #2559 → this PR is merged through the peer proof,
with merged foundations #2562 and #2563. This branch is composed with main;
the peer squash has the exact same tree as its locally validated input.
Every current-head CI and review gate still applies to this PR. Its explicit
lock-limit contract replaces the old timing constants; no compatibility arity
or implicit bounds remain. Pin acquisition and shutdown reuse the existing
milliseconds schema. The obsolete entry-enumeration limit and its orphaned
count schema are removed. System Perl with its core Fcntl module is required
for qualified pins; unsupported hosts fail closed. The merged #2566 tree is
identical to its locally validated composition. Composing that squash preserves
this branch's exact source tree, including the descriptor-binding guard and
post-ACL identity checks; all current-head CI and review gates still apply.

## Related Issues/PRs

PR #2603 supplies the descriptor-bound probe runner; this branch merges it,
so PR #2603 must merge first. PR #2530 does not call qualified roots yet.
PR #2528 owns the full-stop contract.

## Checklist

- [x] Final composed implementation and adversarial standards pass complete.
- [x] Final serial native qualification and packaged proofs complete.
- [ ] Current-head CI and full review settled.
