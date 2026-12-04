<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): confine file calls to the scratch volumes

## Overview

For issue #2507: the Kubernetes provider's `write-file!` and `read-file` now act only inside the
pod's scratch volumes, `/work` and `/tmp`. A path outside them is refused before any kubectl call;
symlinks that resolve outside them are refused inside the container before reading or writing.
Both refusals are `:unauthorized`, so the lifecycle receipts them as refused.

API surface class 1: in-process EDN.

## Layer

Adapters: the provider's file calls. Base branch: `feat/agent-environment-kubernetes-kind`, which
is PR #2600 (stacked on PR #2592); this PR retargets to `main` once the stack below it merges.

## Motivation

Issue #2507 asks that path traversal and symlink escape be rejected before execution or data
movement. Until now a file call ran any absolute path through `sh`: `/etc/...`, `..` segments, and
symlinks a workload planted in `/work` were all followed. The pod's root filesystem is read-only and
the container runs as `nobody`, so writes outside the scratch volumes already failed. Reads did not,
and the contract should not rest on image details.

Copilot's first review found two more, fixed here:

1. The write script ran `mkdir -p` before checking where the parent resolves, so writing
   `/work/etcdir/new/file` with `/work/etcdir -> /etc` tried to create `/etc/new` first. It now
   checks the nearest ancestor that exists (a symlink counts) before creating anything, then checks
   the created parent again.
2. Shell command substitution drops a trailing newline, so `/work/report\n` could resolve as
   `/work/report`. A path holding any control character is now refused before any call.

Its next review found one more, fixed here: the scripts took each resolved name through
`$(readlink -f ...)`, which drops trailing newlines. A plainly named link to a target whose name
ends in a newline passed the lexical check. It resolved to the name without the newline, and the read returned that
other file.
Each name is now resolved with a trailing marker, `readlink -f
"$1" && echo .`, and only the marker and readlink's own newline are stripped. Parents are cut by
parameter expansion, `${1%/*}`, rather than `dirname` in a command substitution.

The review after that found one more: a read whose link could not be resolved exited 1.
This included a link into a missing directory outside, or a loop.
It was reported as a failed read rather than refused.
A read that does not resolve now checks its nearest existing ancestor, as the write already did.
An ancestor that cannot be resolved or resolves outside gives the escape exit; one inside means the file is missing.
Refusing every resolution failure outright would have reported a plain missing
directory such as `/work/nodir/file` as an escape.

## Changes in Detail

1. `files` (new):
   1. `scope-refusal`: nil only for a path strictly under a scratch root, with no empty, `.` or `..` segment and no
     control character.
      Roots come from the manifests' volume list, so the two cannot drift.
      A root itself and a prefix lookalike such as `/workshop/a` are refused.
   2. `scripts`: the read script resolves the path with `readlink -f` and reads it only when the
      result is under a scratch root. The write script first resolves the nearest existing ancestor,
      then creates the parent and resolves it. When the path itself is a symlink, it resolves its target.
      It writes only when all stay inside. Either exits `path-escape-exit` (3) otherwise, or
      when a symlink cannot be resolved. Every resolved name is kept exactly, trailing newlines
      included.
   3. `written` and `read-back`, moved from the provider, map that exit to `path-escapes-scratch`.
2. `provider`: `write-file!` and `read-file` check `scope-refusal` before the UID guard, so a refused
   path makes no cluster call at all.
3. Two message keys: `path-outside-scratch` and `path-escapes-scratch`.

## Design Notes

The lexical check alone cannot see symlinks.
An in-container check alone would still spend a cluster call on a path that can never be allowed, so both run.
A workload can still race the script by swapping a symlink between the check and the read.
That only lets it read files inside its own container, which it can already read with `exec`.
The check is defense in depth for the contract, not the tenant boundary.
The tenant boundary is the namespace, the pod security context and the
RuntimeClass.

## Testing Plan

1. Brick tests: 36 tests and 121 assertions in the component cover every allowed and refused path shape, including
  control characters.
   They cover the escape exit mapped to `path-escapes-scratch` for reads and writes, and both scripts checking every
   scratch root.
   A provider write to `/etc/passwd` and read of `/work/../etc/passwd` are refused with no kubectl call.
2. `bb test:kind` on a local kind cluster. The new test plants `/work/link -> /etc/hostname` and
   `/work/etcdir -> /etc` in a running pod. A write and read of `/work/out.txt` work. Reading
   `/work/link`, writing `/work/etcdir/planted`, writing `/work/link` and writing
   `/work/etcdir/new/planted` are all refused in the container, and `/etc/new` does not exist
   afterwards. A plainly named link to `/work/report` plus a newline, beside a decoy at
   `/work/report`, reads the link's real target. Reading `/work/badlink` (into a missing directory
   under `/etc`) and `/work/loop` is refused; reading `/work/nodir/file` is a not-found read
   failure. No namespaces were left.
3. Mutation checks on kind: with the read script reduced to `cat "$1"`, the symlink read test fails.
   With `mkdir -p` before the ancestor check, the nested write returns `file-write-failed` instead of the refusal, and
   the test fails.
   With names resolved through a bare `$(readlink -f ...)`, the newline-link read returns the decoy and the test fails.
4. The same scripts in the pinned busybox image: the old read returned the decoy, the new one the link's target.
   Escapes through `/work/link` and `/work/etcdir` are still refused.
   A dangling link out, a path under it and a loop are refused.
   A missing file, a missing directory inside and a missing path under an inside link are not found.
   Plain nested writes and reads work.
5. clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

Local kind evidence only; nothing here is a real EKS observation.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2507; parent tracker issue #2439. Depends on PR #2600 and the PRs under it.

## Checklist

- [x] Lexical and in-container scope checks, with brick and kind tests
- [x] Gate 1 and gate 2 reviews before the first push
- [x] Copilot round 1: ancestors checked before mkdir; control characters refused
- [x] Copilot round 2: resolved names kept exactly
- [x] Copilot round 3: unresolvable reads refused, missing paths inside still not found
- [ ] Stack below merged; this PR retargeted to `main`
- [ ] CI green, Copilot threads resolved, squash-merged
