<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(agent-environment-kubernetes): split the check that others are refused

## Overview

`other-principals/answers`, which asks for everything that a target must
refuse other principals, ran to 84 lines. It is now 32, and each group of
questions it asks has a function of its own. What the check asks a cluster is
unchanged.

## Motivation

The rules review of #3213 noted that `answers` ran past one screen (dewey 002).
Its parts could not become functions in the same file, as they would have passed
the limit of three layers. That PR left the split to this one.

## Changes in Detail

1. `refusal_target.clj` takes `questions` and `asked-in`, which turn verbs and
   resources into the questions of `kubectl auth can-i`. They use only what is in
   that file and `grants.clj`.
2. `tried_objects.clj` (new) holds the objects that others try to make: the
   workloads, the kinds that limit pods, the Secrets and the volume. Two new
   functions, `with-labels` and `without-labels`, give those tried in each place.
3. `other_principals.clj` keeps the rest. Five new functions hold what `answers`
   built inline: `guarded`, `acting-as`, `constrained`, `routes-by-any-name` and
   `rewriting`. Two small ones, `granted` and `granted-anywhere`, replace a lookup
   that was written out 13 times.
4. In the tests, `wrong-answers` replaces a lookup that was written out 23 times.
   Seven of those asked at two isolation levels and now ask at one, as the others
   did. The check asks others the same at each level, and other tests still use two.

## Testing Plan

1. Every call that the scripted principals receive in `other_principals_test.clj` was
   recorded, with each result, before and after the change to the source: 77,928
   calls in 50 runs. They are the same. Only the order of the calls differs.
   Random names were masked.
2. With one question removed from the new code, 48 of the 50 runs differ, so the
   comparison does notice a change.
3. The three commits were compared with each other the same way. Each passes the
   tests alone.
4. `other_principals_test.clj`: 24 tests, 132 assertions, all passing.
5. Not run on a cluster. The calls are the ones that #3213 ran on Kubernetes 1.37.

## Deployment Plan

Merging is enough. No caller changes.

## Related Issues/PRs

1. #3213 added the check.

## Checklist

- [x] The calls and results are the same before and after
- [x] No file passes three layers
- [x] Each commit passes the tests alone
