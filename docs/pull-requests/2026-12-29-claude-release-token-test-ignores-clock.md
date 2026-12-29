<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(phase-software-factory): the release token test leaves out the anomaly's clock

## Overview

`test-a-release-hands-the-executor-a-string-token-or-its-refusal` checks that a refused token's value appears
nowhere in the anomaly. It now checks the anomaly without `:anomaly/at`, its construction time. Only the test
changes.

Base branch: `main`.

## Motivation

The check printed the whole anomaly and looked for `4242`, the value of the refused token. `:anomaly/at` is a
`java.time.Instant`, which prints as `#object[java.time.Instant 0x<identity hash> "<time with nanoseconds>"]`.
Those digits are not fixed, so `4242` can appear in them by chance:

- Nine digits of nanoseconds give six places for a run of four digits, about 1 in 1,700 per anomaly.
- The 8-digit hex identity hash gives five more, about 1 in 13,000.
- The test checks nine refused anomalies, so a test run fails about once in 160.

A dogfood run's verify phase hit this on a task that changed only policy-pack code. Its next two implement
rounds each ran out of turns on the failure. One of them found that the test passed when it ran it again.

The Anomaly schema in `anomaly/contract.clj` is closed: type, message, data, the time and an optional subtype.
Only the time prints differently from run to run, and the clock sets it, never the token. The check still covers
every key the value could leak into.

## Changes in Detail

| File | Change |
|------|--------|
| `components/phase-software-factory/test/.../release_publish_test.clj` | The no-leak check prints `(dissoc given :anomaly/at)`. A one-line comment says why. |

## Testing Plan

- With an `:anomaly/at` of `1767030000` seconds and `424200000` nanoseconds, `(str anomaly)` contains `4242`.
  The same map without `:anomaly/at` does not.
- `release-publish-test` passes.

## Deployment Plan

Nothing to deploy. Only a test changes.

## Related Issues/PRs

The test came in with #3368.

## Checklist

- [x] Every claim above checked against main
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
