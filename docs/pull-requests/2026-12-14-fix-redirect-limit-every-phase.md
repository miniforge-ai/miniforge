<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: the redirect limit covers every phase

## Layer

The workflow execution machine, and two deploy workflow definitions.

## Overview

A run fails after five redirects, but only when the failing phase is named `review`, `verify`, `release` or
`implement`. A phase with any other name could go back without limit until the run reached 50 phases. The limit now
covers every phase.

## Motivation

A test project with its own draft and check phases never got a compliant draft. It ran 25 attempts before it stopped.
With a real model, each attempt costs money. The shipped deploy workflows have the same gap: a failed `validate` goes
back to `deploy` the same way.

A phase that named itself in `:on-fail` had the opposite problem. Its first failure ended the run with
`Invalid phase transition event`, though the workflow validated.

## Behavior changes

1. Any phase whose redirect can lead back to it counts against the limit. Past the limit, the run fails with
   `:max-redirects-exceeded`.
2. Any phase can name itself in `:on-fail`. The existing limit of three failures in a row also applies.
3. A redirect that cannot lead back, such as one to an undo phase that ends the run, always runs and is not counted.
   For the four named phases this is new: a terminal verdict or a spent limit used to skip it. No shipped workflow has
   such a redirect. An undo phase that the run can go back from does count, and a spent limit skips it.
4. Failure verdicts now work in every phase. Before, only the four named phases read them. A terminal verdict ends the
   run instead of going back. An infrastructure verdict runs the phase again; a run allows one such retry in total.
5. `provision` and `deploy` still end the run on their first failure. They named themselves in `:on-fail`, which never
   worked and would now apply the change again. Those two entries are removed.

## Changes in Detail

1. `state_transitions.clj`: the list of four phase names is gone. Every failure gets the guarded form, as Phase 3 of
   the design document planned.
2. `state_targets.clj` (new): where each phase goes on success and on failure, moved out of `state_transitions.clj`.
   `state_topology.clj` builds the graph of those targets once per workflow.
3. `quick-deploy` and `standard-deploy`: the self-redirects are removed.
4. The design document, the user guide and the docstring of `standard_guards_and_actions.clj` describe the limit.
5. `components/workflow/deps.edn`: the tests load the deploy workflows.
6. A separate commit has the stratum metadata that the commit hook adds to two test files.

## Testing Plan

1. `state-topology-test`: which redirects are limited, for phase names the engine does not know.
2. `redirect-cap-error-test`: a company's phases stop at the limit and say why, a phase can retry itself, and the
   failure verdicts work. A final undo phase runs after a spent limit and after a terminal verdict, for a company's
   phase and for `release`.
3. `deploy-workflow-redirect-test` (new): a failed apply ends the run, and a failed validation redeploys five times at
   most.
4. `guards-test`: one test relied on unknown phases having no guards. It now checks that their guards are validated.
   `visualize-test`: the same assumption is gone from one test's description.
5. The test project from the Motivation, run against this branch: 6 attempts, the first and five retries.

## Deployment Plan

None. A run saved before this change resumes: state names and saved fields are the same.

## Related Issues/PRs

Found in the production-readiness review of 2026-12-14. No issue was filed.

## Checklist

- [x] The four named phases keep their limit, retry and verdict rules for a redirect that can lead back.
- [x] No shipped workflow starts to repeat an infrastructure change by itself.
