<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: `let-ok` stops at an anomaly behind a destructuring binding

## Layer

Two macros: `let-ok` in `anomaly` and `when-let-ok` in `dag-executor`.

## Overview

`let-ok` returned the first anomaly only when its binding was a plain symbol. With `[{:keys [a]} (step)]` it ignored an
anomaly and ran its body with `a` as nil. It now checks the value first and takes it apart second.

## Motivation

The macro checked the binding form itself. A destructuring form read back as an expression is a new map, and a new map
is never an anomaly. A test for #2424 found it: a damaged file read as no file.

## Behavior changes

Three calls in `job-service` destructure. Each refused before and still does, but gave the wrong reason:

1. `control/queue!`: after a stale write it checks authorization again. A refusal there came back as a stale control.
   The caller now gets `not-found`, the service's answer for every run it may not act on.
2. `outcome/claim!`: a store that could not read the run's history came back as a stale revision. The caller now gets
   the store's failure.
3. `provider-control-authority/apply-effect!`: the same store failure came back as a stale control.

## Changes in Detail

1. `let-ok` and `when-let-ok` bind each value to a name of their own, check it, then bind it as the caller wrote.
2. No call of `when-let-ok` destructures today. An err there came back as a map made from the binding form.
3. A separate commit has the stratum metadata that the commit hook adds to three of the files.

## Testing Plan

1. `let-ok-test` and `when-let-ok-test`: a destructured value is bound, and a destructured failure is returned as it is.
   Both fail without the fix.
2. `job-service`'s `control-test`: authorization refused after a stale write is the answer. It fails without the fix.

## Deployment Plan

None.

## Related Issues/PRs

Found while working on #2424.

## Checklist

- [x] A plain symbol binding behaves as before.
- [x] Every call that destructures was checked.
