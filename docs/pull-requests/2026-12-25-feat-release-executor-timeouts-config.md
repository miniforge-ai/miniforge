<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(release-executor): read the git and gh deadlines from config

## Overview

The release executor's two deadlines now come from
`config/release-executor/timeouts.edn`, checked against a schema when the
namespace loads. One is for a remote-facing git or gh call (5 minutes), and
one is for the local config listing and `git remote get-url` calls
(30 seconds). Before, both were constants in code. The shipped values are
the same, so no run changes.

## Motivation

1. Rule 007 keeps tunable values in EDN. #3309 did this for the fix path's
   local git deadline (`bounded-git-config`). The release executor's two
   deadlines stayed in code: `shell/default-timeout-ms` and
   `git/config-list-timeout-ms`.
2. A slow link may need a longer push deadline, and a loaded machine a
   longer listing deadline. Changing either meant a code change.

## Changes in Detail

1. New `components/release-executor/resources/config/release-executor/timeouts.edn`:
   `:release-executor/default-timeout-ms 300000` and
   `:release-executor/config-list-timeout-ms 30000`. Each has a comment
   on what it bounds and why that value, moved from the code's
   docstrings.
2. New `release-executor.timeouts-config`, the same shape as #3309's
   `bounded-git-config`:
   1. `default-timeouts`: the shipped values, used for a key the file
      leaves out.
   2. `TimeoutsConfig`: each deadline is a positive whole number of
      milliseconds.
   3. `configured-timeouts`: `m/coerce` over the defaults merged with the
      file. It throws on a bad value, so a bad deadline stops startup.
   4. `timeouts`: loaded from the file when the namespace loads.
3. `shell/default-timeout-ms` and `git/config-list-timeout-ms` stay vars,
   so their callers and the tests that redefine them are unchanged. Each
   now reads its value from `timeouts-config/timeouts`. Their docstrings
   name the file.
4. `components/release-executor/deps.edn` names `metosin/malli`, which the
   new namespace uses directly. It was already on the classpath through
   anomaly.

## Testing Plan

1. New `timeouts_config_test.clj`:
   1. Both deadlines from config are used, the shipped file's values are
      the ones loaded, and `shell/default-timeout-ms` and
      `git/config-list-timeout-ms` are the loaded values.
   2. With no keys the shipped values apply, one key set leaves the other
      at its fallback, and a deadline of 0, -1, 1.5, "30000" or nil is
      refused, for each key.
2. New `timeouts_config_load_integration_test.clj` in projects/miniforge,
   since each test reloads three namespaces and took over 100 ms:
   1. New values in timeouts.edn reach `shell/default-timeout-ms` and
      `git/config-list-timeout-ms` when the namespaces load, and a reload
      from the shipped file restores 5 minutes and 30 seconds.
   2. A deadline of 0 stops the namespace loading.
3. Run through the shared JVM lock: the two new namespaces with
   release-executor's git and shell tests, `push_config_integration_test`
   and pr-lifecycle's `bounded_git_integration_test`, which redefine these
   deadlines. 47 tests, 334 assertions, 0 failures. The new brick tests
   take under 6 ms each.
4. Mutants, each written to disk, run, and restored. All 9 were killed:
   1. `configured-timeouts` ignoring the file.
   2. `configured-timeouts` not checking it.
   3. The fallbacks winning over the file.
   4. A listing deadline of 0 accepted.
   5. `timeouts` not loaded from the file.
   6. A wrong fallback for the call deadline.
   7. shell keeping its own 5-minute constant.
   8. shell reading the listing deadline's key.
   9. git keeping its own 30-second constant.
5. After the mutants were restored, the same run had 0 failures. No test
   ran `gh`.
6. `bb test:graalvm` passes: the namespaces still load in Babashka.
7. clj-kondo: 0 errors and 0 warnings on the changed Clojure files.
   stratum-lint passes on them.

## Deployment Plan

No migration. The shipped file has the values the code had. A deployment
that sets a different deadline edits `timeouts.edn` on the classpath. A
value that is not a positive whole number stops the release executor's
namespaces from loading, with malli's error.

## Related Issues/PRs

1. #3309: the same change for the fix path's local git deadline, which this
   follows.

## Checklist

1. Tunable values are in EDN, with a schema and a fallback (rule 007).
2. No throws or try/catch in the new code beyond `m/coerce` at load,
   where a bad config must stop startup (rule 005).
3. Each file stays within 3 layers (SL003); stratum-lint passes.
4. Tests of 100 ms or more are in projects/miniforge/test (polylith rule).
5. New Clojure files carry the Apache 2.0 header.
6. No test runs `gh`.
