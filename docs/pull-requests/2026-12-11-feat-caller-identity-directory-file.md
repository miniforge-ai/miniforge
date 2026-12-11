<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(caller-identity): load the signing-key directory from an owner-only file

## Overview

This PR loads the signed reference adapter's directory from a file (#2508). The directory holds every caller's
signing key, so a file whose permissions grant anything to group or others is refused before it is read. Stacked
on #2843, which adds the signed adapter.

## Motivation

The deployable composition of the hosted job service needs the keys from a file it mounts, and the file is a
secret. ssh refuses a private key others can read for the same reason.

## Layer

Adapter: `caller-identity` only. Base branch: `feat/caller-identity-signed-requests` (#2843). No new dependencies.

1. Owning brick: `caller-identity`.
2. Affected projects: `job-service` (alias `js`) and the development profile.

## Changes in Detail

1. `reference/secret-file` (new):
   1. `exposed`: the permissions group and others hold on the file, following links; `unreadable-directory` when
      they cannot be read, as on a file system without POSIX permissions.
   2. `owner-only`: nil, or `exposed-directory` naming those permissions.
   3. `read-edn`: the directory once `owner-only` passes.
2. `reference/directory`: a file that does not read is `unreadable-directory` holding only its path, not the
   reader's message, which can quote the text it stopped at, a key included. This covers `load-reference-adapter`
   too, whose directory may now hold keys.
3. `interface`: `load-signed-reference-adapter`, `signed-reference-adapter` over the file's directory.
4. Messages: `exposed-directory`.

## Design Notes

1. Required file permissions: mode 0600 or 0400. Group and other bits must all be clear; the owner's bits are not
   checked. See Known Limits for what the mode check leaves to the deployment.
2. A file whose permissions cannot be read is refused, not trusted.

## Known Limits

The check reads POSIX permission bits by path. What it does not cover, the deployment must:

1. The file's owner is not checked. A service running as root, or with `CAP_DAC_OVERRIDE`, loads a 0600 file
   another user owns, and that user can rewrite the keys.
2. ACLs are not checked. On macOS an ACL can grant others read while the mode bits stay 0600, and the file loads.
   On Linux an ACL's mask shows in the group bits, so it is refused.
3. The permissions are read before the file is opened, so a user who can write any directory on the file's
   resolved path can swap it between the two. Every such directory must be writable only by the service's user.
4. Kubernetes: with an `fsGroup`, the kubelet adds group read to Secret files, so `defaultMode: 0400` arrives as
   0440 and is refused. Without one, a non-root service cannot read the root-owned file. Running as root reads it.
   I have not checked this on a cluster; the deployable composition PR settles how the file is mounted.

## Testing Plan

1. `secret_file_test`:
   1. Modes 0600 and 0400 load, and the adapter authenticates a signed request.
   2. Modes 0644, 0604, 0620, 0610, 0602 and 0601 are `exposed-directory`, naming the permissions, with no key in
      the refusal. A file others may read that is not EDN is `exposed-directory`, so the check comes first.
   3. A link to an owner-only file, as a Secret volume mounts one, is followed and loads.
   4. A path whose permissions cannot be read is `unreadable-directory` from `owner-only` itself.
   5. A missing file is unreadable; a file whose reader error would quote a key is refused without it, by the
      signed loader and by `load-reference-adapter`.
2. Counts: 27 tests, 202 assertions, 0 failures across all eight caller-identity test namespaces, run as the
   mutant runner's baseline through the shared lock.
3. Mutants: 9 of 9 caught. Numbers 22, 24 and 27 ran with #2843's set and move here with the code they test; 23
   now mutates `directory/read-edn`, where the reader's message is dropped. Numbers 34 to 38 came from fresh
   reviews, which found modes, the check's order, links and an unreadable-permission path that no test pinned.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 22 | exposed: group and other permissions are not read | `reference/secret_file.clj` | caught |
   | 24 | read-edn: no permission check | `reference/secret_file.clj` | caught |
   | 27 | load-signed-reference-adapter: reads without the permission check | `interface.clj` | caught |
   | 34 | exposed: permissions that cannot be read count as none | `reference/secret_file.clj` | caught |
   | 23 | directory/read-edn: the reader message is kept | `reference/directory.clj` | caught |
   | 35 | exposed: others may write | `reference/secret_file.clj` | caught |
   | 36 | exposed: the group may run | `reference/secret_file.clj` | caught |
   | 37 | read-edn: read before the permission check | `reference/secret_file.clj` | caught |
   | 38 | exposed: links are not followed | `reference/secret_file.clj` | caught |

## Size

117 reportable lines of 600 against #2843's branch, by `bb pr-budget`, in two commits: the loader (107) and the review fixes.

## Deployment Plan

Nothing deploys. The deployable composition PR mounts the file and calls `load-signed-reference-adapter`.

## Rules Review Notes

1. Exceptions as data (005, 211): `exposed` catches with slingshot `try+` and answers an anomaly; an Error is
   rethrown.
2. Validation at boundaries (004): the directory read from the file is validated by the signed adapter.
3. No dead code (008): each new function is reached from the interface.
4. Localization (050): one new system message.
5. Stratified design (210): `secret-file` has three layers.
6. Secrets: refusals hold the path and permission names, never the reader's message or a key; tests check each.

## Related Issues/PRs

1. Issue #2508: authenticated durable job API for consuming applications.
2. #2843: the signed reference adapter this loads a directory for.

## Checklist

- [x] Owner-only directory file
- [ ] CI green, Copilot threads resolved, squash-merged
