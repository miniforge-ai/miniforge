<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a rebased commit is signed the way its checkout says

## Overview

The rebase of a stale PR branch now signs with the program and the key that the
checkout's git config names, also when it names them by a relative path.

## Motivation

The rebase replays commits in a temporary repository (#3422). It took over whether to
sign and with which key, but not which program signs. Git looks for a relative key or
program from the top of the checkout, and in the temporary repository it found neither.
Signing then failed, and the rebase stopped with nothing pushed.

## Layer

Application: the `pr-lifecycle` component.

## Changes in Detail

1. `branch_rebase/replay.clj` takes every `gpg.*` setting over, not only `gpg.format`.
2. `option`, new, gives a relative path its full one. It does so for `user.signingkey`, and
   for a signing program whose name has a `/`, when that path is a file in the checkout.
   A key written out, a key id and a bare program name stay as they are.

## Testing Plan

1. `the-checkout-s-program-signs-with-its-key-test`, new, in `projects/miniforge/test`.
   A stand-in SSH signer signs the replayed commit in three cases: a program and a key
   named by relative paths, a program named by its full path, and a key written out. All
   three failed before the change.
2. Four changes to the code each made that test fail: no `gpg.*` setting but the format, a
   relative program left as it is, a relative key left as it is, and a full path given to
   a value that is no file.
3. The suite's 21 tests pass with a global git config that has no identity and a signing
   program that fails.

## Deployment Plan

Merge to main. No configuration changes.

## Known Limits

1. The replay runs the signing program that the checkout's config names, as the fix loop's
   commit does. The rebase's fetch and push already run the SSH command and credential
   helper it names.
2. A relative path inside `gpg.ssh.defaultKeyCommand` is not found. The setting is a command
   line, not a path. Signing then fails, and nothing is pushed.
3. An OpenPGP key id that is also the name of a file at the top of the checkout is taken
   for that file. Signing then fails, and nothing is pushed.

## Related Issues/PRs

1. #3422: the rebase this completes.
2. #3051: the issue behind both.

## Checklist

- [x] Added tests.
