<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the signing test's stand-in gpg reads the commit git sends it

## Overview

`commit-fix-signs-when-commit-gpgsign-is-set-test` sometimes failed with
`git commit-tree failed: error: gpg failed to sign the data:` followed
by the stand-in's own `[GNUPG:] SIG_CREATED` line. Its stand-in for gpg
now reads its stdin to the end before it prints anything, as gpg does,
so git's write of the commit to it cannot fail. Test-only; no source
change.

## Motivation

1. `stand-in-signer` is a `/bin/sh` script that printed the status line
   and a stub signature and never read its stdin.
2. git writes the commit it signs to the program's stdin. It fails the
   signing when that write fails, even when the status output says
   SIG_CREATED.
3. When the script exits before git has written the commit, the write
   fails with a broken pipe. A commit that fits in the pipe buffer is
   usually written before the script exits, so the test passed on most
   runs and failed on some, as it did in one CI run while passing on the
   same code in another.

The mechanism, shown without relying on timing, in a scratch repository
outside the suite. Only that repository's own config set
`commit.gpgsign`, `gpg.format openpgp` and `gpg.program`. Each case is
`git commit-tree -S` run 20 times, with git 2.48.1:

1. The old script, a 6-byte message: 20 signed.
2. The old script, a 200,001-byte message, larger than a pipe buffer: 20
   failed, each with `error: gpg failed to sign the data:` and the
   `[GNUPG:] SIG_CREATED` line, the error the CI run showed.
3. The new script, a 6-byte message: 20 signed.
4. The new script, a 200,001-byte message: 20 signed.

## Changes in Detail

1. `fix-loop-stage-test/stand-in-signer`: the script's first command is
   `cat >/dev/null`, and its docstring says why it reads its stdin.

No other test in the file changes, and the file does not move.

## Testing Plan

1. The namespace on the JVM: 18 tests, 85 assertions, 0 failures, 0
   errors.
2. The namespace under babashka 1.12.217: the same counts.
3. The signing test alone, 50 times in one JVM: 50 passed.
4. The same 50 runs with main's stand-in put back in memory also passed
   50 times. Locally the race does not show in the test itself, so these
   runs show only that the change breaks nothing; the scratch
   repository above is what shows the cause and the fix.
5. Other tests that set `gpg.program`: on main, only
   `branch_rebase_integration_test` and `push_config_integration_test`
   do, and each checks that the program never runs. Neither depends on
   it producing a signature, so neither has this race. No other test
   prints `SIG_CREATED`.

## Deployment Plan

None.

## Related Issues/PRs

1. #3277 (merged): added the signing test.

## Checklist

1. Test-only: no source change.
2. Only `stand-in-signer` changes.
3. The scratch repository shows the old script fails and the new one
   passes, every time, on a payload larger than a pipe buffer.
