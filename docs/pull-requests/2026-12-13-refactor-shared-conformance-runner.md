<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(conformance): one runner for every port's conformance fixture

## Overview

This PR moves the code that runs a conformance fixture's checks out of
`audit-sink` and into a new `conformance` component. The audit sink's
fixture now uses it. API surface class 1: in-process protocols and EDN
values.

## Motivation

Issue #2734 asks for a conformance fixture for each thing miniforge needs
from its host. The audit sink has one on main, and the image registry and
key custody fixtures are written. Each needs the same runner, and without a
shared one each would define its own.

## Layer

Application: a component with one function, used by test fixtures. No
default project contains it.

## Changes in Detail

1. `conformance`, `interface.clj`: `run` takes `[id check]` pairs and a
   function that makes a target.
   1. Each check gets a fresh target and returns `[passed? detail]`, or nil
      when the target lacks what it needs.
   2. A nil is `:check/unrun`, never passed. A check that throws, in making
      its target or after, is `:check/failed`, and the rest still run. That
      includes a broken assertion, which is not an `Exception`.
2. `audit-sink`, `conformance.clj`: `checked` and `detection` are gone, and
   `tampered` takes the target. `conformance/checks.clj` loses `result` and
   `unrun`. The four checks themselves are unchanged.
3. The hosting-target contract names the shared runner.

### Behavior change

A check that throws used to record the exception's text. It now records the
class alone, as `{:thrown "clojure.lang.ExceptionInfo"}`. Conformance
results become evidence, and an adapter's exception can quote a credential.
Someone debugging an adapter has to run the failing call to see the text.

## Testing Plan

1. `conformance/interface_test.clj` covers each outcome, the fresh target
   for each check, and a target maker that throws.
2. The audit sink's conformance tests pass. Two of them now expect the
   exception's class where they expected its text.

## Deployment Plan

Merge. Only tests call the audit sink's fixture today.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2748: the contract. #2782: the audit sink's fixture.

## Follow-ups

1. The image registry port and its fixture, which use this runner.
2. Move the key custody fixture onto it once that PR merges.

## Checklist

- [x] Tests written with the code
- [x] Contract updated
- [x] No new external dependency
