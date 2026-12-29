<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the observe phase's PR monitor watches only its run's PRs

## Overview

After release, the observe phase starts the PR monitor. The monitor config named no PRs, so the monitor watched every
open PR its author had opened. The phase now passes the run's own PR numbers to the monitor as `:pr-numbers`, and the
monitor watches only those.

Base branch: `main`.

## Motivation

- The monitor's author defaults to the authenticated gh login, which is the operator's own account.
- Every PR that account opened was therefore in scope: PRs from other runs, other agent sessions, or opened by hand.
- A monitor that stays alive routes review comments on those PRs to fixes and can push to branches its run never
  opened.
- The monitor loop already supports a list of PRs. With `:pr-numbers` in its config, `step-monitor-loop!` polls with
  `pr-poller/poll-prs`, and it stops when none of them is open. Nothing in `components/pr-lifecycle` changes.

## Changes in Detail

| File | Change |
|------|--------|
| `components/workflow/src/ai/miniforge/workflow/observe_phase.clj` | `enter-observe` reads each PR info's number with the keys the worklist reads, in its order (`:pr/number`, `:pr-number`, `:pr/id`), and sets them in the monitor config as `:pr-numbers`. When no PR info has a number, the phase skips instead of watching every PR by the author. `:observe/prs-monitored` counts the PR numbers. The three skip reasons come from the message catalog. |
| `components/workflow/resources/config/workflow/messages/en-US.edn` | The three skip reasons: the two the phase already had, and the new one for PR infos with no number. |
| `components/workflow/test/ai/miniforge/workflow/observe_phase_pr_numbers_test.clj` | New tests: the monitor config holds the numbers from all three key shapes and leaves out a PR info with no number; PR infos with no number make the phase skip without creating or starting the monitor. |
| `work/done/observe-own-prs.spec.edn` | The spec, moved from `work/` now that it is done. |

- A miniforge run wrote the first version of this change from the spec. This PR adds fixes from review:
  - the monitored count no longer includes PR infos without a number;
  - a comment described the old `poll-open-prs` path. It now says why a self-author is still needed: the classifier
    uses it to skip the monitor's own comments;
  - docstrings and comments are cut to the limits in `documentation/documentation-discipline`;
  - a stray layer heading in the test file is removed.
- Not changed: the monitor still runs `gh` in the task worktree, which the run removes when it ends. That is a
  separate task, as the spec says.

## Testing Plan

- The new tests and `observe-phase-test` pass together: 14 tests, 81 assertions.
- With main's `observe_phase.clj` and the new tests, 6 of the 8 new assertions fail.
- clj-kondo, cljfmt and stratum-lint are clean on the changed Clojure files.

## Deployment Plan

None. The change takes effect in the next run that opens a PR.

## Related Issues/PRs

None.

## Checklist

- [x] The new tests fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
