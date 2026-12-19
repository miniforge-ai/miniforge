<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(audit-sink): load on the minimum Babashka, and test the components there in CI

## Overview

`audit-sink` did not load on Babashka 1.12.215, the minimum `bb.edn`
declares. Its `entry` namespace caught `StackOverflowError` by class
name, and that Babashka cannot resolve the class. This PR matches the
error by class name at run time instead. The CI job that checks the
minimum Babashka now runs the Babashka compatibility tests, so a gap
like this fails CI.

## Motivation

On Babashka 1.12.215, `bb test:graalvm` on main stops with this error
and exits 1:

```text
Failed to require ai.miniforge.audit-sink.interface: Unable to resolve classname: StackOverflowError
```

The `babashka-minimum` CI job did not catch it. That job runs
`check:bb-classpaths`, which loads each bb task's entry namespaces only.
`audit-sink` loads through `test:graalvm`, which that job never ran.
Every other job uses the newest pinned Babashka, which resolves the
class.

## Changes in Detail

- `audit_sink/entry.clj`: a private `stack-overflow?` compares the class
  name of a thrown value with `java.lang.StackOverflowError`.
  `first-text` and `decode` still return nil for an exception. They now
  catch `Throwable` after that, return nil for a stack overflow, and
  rethrow any other `Error`. An overflowing record or text still yields
  nil, as before.
- `.github/workflows/ci.yml`: the `babashka-minimum` job gains a step
  that runs `bb test:graalvm` after the classpath check. Its log is
  uploaded with the job's other logs.

## Testing Plan

- Babashka 1.12.215, `bb test:graalvm`:
  - main: the error above, exit 1.
  - this branch: 17 tests, 899 assertions, 0 failures, exit 0.
- JVM `audit-sink` tests (`interface-test`, including the overflowing
  record and text cases, `directory-test` and `conformance-test`):
  45 tests, 163 assertions, 0 failures.
- `bb pre-commit` passed.

## Deployment Plan

No migration or configuration change. The `babashka-minimum` job takes
longer by the time `test:graalvm` needs.

## Checklist

- [x] `audit-sink` loads on the declared minimum Babashka
- [x] CI runs the Babashka compatibility tests on that Babashka
- [x] The new CI step fails on main and passes here
- [x] `bb pre-commit` passed
