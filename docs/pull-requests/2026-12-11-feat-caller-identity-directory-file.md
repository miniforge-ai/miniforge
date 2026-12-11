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
   3. `read-edn`: the directory once `owner-only` passes. A file that does not read is `unreadable-directory`
      without the reader's message, which can quote the text it stopped at, a key included.
2. `interface`: `load-signed-reference-adapter`, `signed-reference-adapter` over the file's directory.
3. Messages: `exposed-directory`.

## Design Notes

1. Required file permissions: mode 0600 or 0400. Group and other bits must all be clear; the owner's bits are not
   checked. On Kubernetes, mount the file from a Secret with `defaultMode: 0400`.
2. A file whose permissions cannot be read is refused, not trusted.

## Known Limits

1. The file's owner is not checked. A file another user owns with mode 0600 loads only if the service can read it,
   which it then cannot unless it runs as that user.
2. The permissions are read by path before the file is opened, so a user who can write the directory holding the
   file can swap it between the two. The directory must be writable only by the service's user, as a Secret volume
   is.

## Testing Plan

1. `secret_file_test`:
   1. Modes 0600 and 0400 load, and the adapter authenticates a signed request.
   2. Modes 0644, 0604, 0620 and 0601 are `exposed-directory`, naming the permissions, with no key in the refusal.
   3. A path whose permissions cannot be read is `unreadable-directory` from `owner-only` itself.
   4. A missing file is unreadable; a file whose reader error would quote a key is refused without it.
2. Counts: 27 tests, 193 assertions, 0 failures across all eight caller-identity test namespaces, run as the
   mutant runner's baseline through the shared lock.
3. Mutants: 5 of 5 caught. Numbers 22 to 24 and 27 ran with #2843's set and move here with the code they test;
   34 came from a fresh review, which found that no test reached `exposed`'s refusal directly.

   | # | Mutant | File | Result |
   |---|---|---|---|
   | 22 | exposed: group and other permissions are not read | `reference/secret_file.clj` | caught |
   | 23 | read-edn: the reader's message is kept | `reference/secret_file.clj` | caught |
   | 24 | read-edn: no permission check | `reference/secret_file.clj` | caught |
   | 27 | load-signed-reference-adapter: reads without the permission check | `interface.clj` | caught |
   | 34 | exposed: permissions that cannot be read count as none | `reference/secret_file.clj` | caught |

## Size

107 reportable lines of 600 against #2843's branch, by `bb pr-budget`, in one commit.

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
