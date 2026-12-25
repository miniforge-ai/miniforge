<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Add `poll-prs` to pr_poller.clj (Layer 2, beside poll-open-prs).

**PR:** [#3341](https://github.com/miniforge-ai/miniforge/pull/3341)
**Branch:** `mf/add-poll-prs-to-prpollerclj-layer-2-besi-05fa678d`

## Summary

Add `poll-prs` to pr_poller.clj (Layer 2, beside poll-open-prs).

## Files Changed

- `components/pr-lifecycle/resources/config/pr-lifecycle/messages/system.edn` (modify)
- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/pr_poller.clj` (modify)
- `components/pr-lifecycle/test/ai/miniforge/pr_lifecycle/pr_poller_test.clj` (modify)

## Test Results

_No test artifacts available._

## Review Decision

**Decision**: conditionally-approved

poll-prs is correctly implemented at Layer 2 beside poll-open-prs: it
  short-circuits the entire poll on any gh DAG error, filters to state OPEN,
  normalises with the existing normalize-pr, and returns dag/ok {:prs [...]}
  — the same shape poll-open-prs returns. The parse-pr-view-json helper
  correctly isolates the try block so recur in poll-prs stays outside it, as
  required by Clojure. All four task-specified tests are present, stub
  run-gh via with-redefs with no network, and cover the specified cases; all
  10926 tests are green. The pre-existing raw prose string in
  poll-pr-for-new-comments is now correctly replaced with a msg/system-t
  catalog lookup, fixing a pre-existing rule 050 violation. Two warnings
  worth a follow-up: pr-view-json-fields should be derived from
  pr-common-json-fields by composition to prevent field-list drift (the
  stated purpose of the extraction), and the JSON-parse-error code path
  introduced by parse-pr-view-json has no test (rule 716). interface.clj
  should be verified for the new export before the function is consumed by
  another component.

### Known issues (non-blocking)

Merged with 4 unresolved non-blocking issue(s) recorded for follow-up:

- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/pr_poller.clj:76` — pr-view-json-fields is a separate string literal that duplicates the content of pr-common-json-fields rather than being derived from it. Rule 007's intent is to prevent drift between related structured strings. If any shared field is added or renamed in pr-common-json-fields, pr-view-json-fields must be updated manually — the same silent-drift risk the task spec said these constants were meant to fix ('overlaps with the poll-open-prs field list').
- `components/pr-lifecycle/test/ai/miniforge/pr_lifecycle/pr_poller_test.clj:91` — Rule 716 (tests-with-code): the JSON-parse-error branch in parse-pr-view-json — and therefore in poll-prs — is a new code path with no test. When run-gh succeeds but returns invalid JSON (or an empty string), poll-prs short-circuits with a :json-parse-error DAG error. The four task-specified tests all stub run-gh to return valid JSON or a DAG error; none exercises the parse-failure branch.
- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/pr_poller.clj:328` — poll-prs is a new public function (defn, not defn-) in an internal namespace. Per Polylith rule 311, cross-component consumption must go through the component's interface.clj. The diff does not show interface.clj being modified. If this function is intended to be called from the DAG executor or any other component (the task spec frames it as serving a 'DAG plan'), the interface export is missing.
- `components/pr-lifecycle/src/ai/miniforge/pr_lifecycle/pr_poller.clj:72` — pr-common-json-fields docstring says 'shared by pr-list and pr-view queries' but this constant is only used directly in poll-open-prs (a pr-list query). The pr-view query (poll-prs) uses pr-view-json-fields. Rule 009: docstrings describe the current contract, not intent.
