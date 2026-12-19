<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): run the GitLab specs on the canonical workflow

## Overview

`work/gitlab-support.spec.edn` and `work/gitlab-support-tasks.spec.edn` name
`:workflow/type :lean-sdlc`. That workflow was removed when the workflows were
consolidated (#434), so neither spec can run. This PR points both at
`:canonical-sdlc`, under the `:spec/workflow-type` key that work-spec
authoring (dewey 021) requires.

## Motivation

A spec whose workflow type is not registered fails before any phase runs:
`workflow-runner.setup/select-workflow-type` takes the spec's `:workflow/type`
as given, and `load-or-create-workflow` rethrows the not-found for every type
except `:test-only` and `:comment-fix`. A dogfood loop found both GitLab specs
in this state.

The registered workflows are `:canonical-sdlc` and `:quick-fix` (in
`workflow-software-factory`) and the `:simple` family (in `workflow`). Both
specs describe a feature across three components (a new `git-provider`
protocol, `pr-lifecycle`, `task-executor`) with integration tests, so they need
the plan, verify and review phases that `:canonical-sdlc` runs. `:quick-fix`
skips planning, and `:simple` skips verify and review.

## How this PR was made

Found by a dogfood loop that checked each unrun spec in `work/` before
launching it. A search of `work/` outside `work/archive/` for workflow-type
values found these two specs as the only users of an unregistered type
(`:standard-sdlc` already has an alias to `:canonical-sdlc`). Specs under
`work/archive/` that name `:lean-sdlc` or other removed types are left as they
are; the archive is a record, not a queue.

## Changes in Detail

1. `work/gitlab-support.spec.edn`: `:workflow/type :lean-sdlc` becomes
   `:spec/workflow-type :canonical-sdlc`.
2. `work/gitlab-support-tasks.spec.edn`: the same change.

`select-workflow-type` reads `:spec/workflow-type` first and falls back to
`:workflow/type`, so the key change does not alter which workflow runs.

Both specs still lack the `:spec/priority` block and theme that dewey 021
requires; 50 of the 81 specs in `work/` lack it too. No theme in
`work/themes.edn` covers GitLab or git-provider support, so the theme and tier
are left for the operator.

## Testing Plan

1. `grep` of `work/` outside `work/archive/` for `:workflow/type`,
   `:spec/workflow-type` and `:workflow-type` values: every value is now
   `:canonical-sdlc`, `:simple` or the aliased `:standard-sdlc`.

## Deployment Plan

Spec data only; no code changes.

## Related Issues/PRs

1. #434 removed `lean-sdlc-v1.0.0.edn`.

## Checklist

- [x] Spec data only, no code
- [x] PR document added
