<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): without-interrupt runs under babashka

**Branch:** `mf/fix-without-interrupts-loop-init-replace-0cc16866`
**Base:** `main`

## Overview

`without-interrupt`, which lets a container's cleanup finish when its caller is
interrupted, threw on every call under babashka. It no longer does. Nothing changes
on the JVM.

## Motivation

[miniforge-ai/miniforge#3058](https://github.com/miniforge-ai/miniforge/issues/3058):
the function read the pending interrupt with `(Boolean/valueOf (Thread/interrupted))`.
Babashka picks the overload that takes a string, and throws `ClassCastException`. The
cleanup had already started on its own thread by then, so the caller went on without
waiting for it. One test failed every time, and two others about one run in five.

Agents run these tests under babashka when the shared JVM slots are busy, and the
failures sent them after a fault that was not theirs.

## Changes in Detail

1. The loop starts from `(identity (Thread/interrupted))`. The flag has to be boxed,
   because on the JVM `recur` cannot give a primitive local the boxed `true`;
   `identity` does that without calling a `Boolean` method. A comment says so.
2. A new test covers an interrupt that arrives while the function it runs is still
   going, which no test did. The function finishes without seeing the interrupt, its
   value is returned, and the interrupt is set on the caller again.
3. The spec moves to `work/done`.

Miniforge wrote the fix in a dogfood run. Review added the test, which the spec asks
for and the run left out.

## Testing Plan

1. `oci-cli-test` passes under babashka. The new test ran 200 times in a row there
   without a failure.
2. Five deliberate breakages of `without-interrupt`, the old code among them, each
   fail a test under babashka.
3. The fix alone passed `bb test` on the JVM in the dogfood run. CI runs the new test
   there.

## Deployment Plan

Merge normally. There is nothing to migrate.

## Related Issues/PRs

1. Fixes [miniforge-ai/miniforge#3058](https://github.com/miniforge-ai/miniforge/issues/3058).

## Checklist

- [x] Adversarial review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for every changed behavior
- [ ] CI green
- [ ] Copilot review answered
