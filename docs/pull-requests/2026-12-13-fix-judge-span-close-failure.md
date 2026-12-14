<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment): a span that cannot be timed never changes the judge's outcome

## Overview

The readiness judge times its work as latency spans. When timing one failed, the
whole judge call failed with it. Now the span is lost, the failure is counted, and
the call goes on. Closes #2946.

## Motivation

`latency/timed` read the clock and handed on the span outside any catch. A throw
there left the judge call as if the provider had thrown:

1. a verdict already reached was lost, and the call was receipted failed; and
2. the call stayed recorded as one that may still run, so a later cancel could not
   confirm the environment had stopped.

PR #2852 fixed one case, a call span that failed to close after a grant lookup threw.

## Layer

Domain: `latency` and `agent-environment`.

## Changes in Detail

1. `latency/timed` takes a `failed!` function, after `keep!`. It receives whatever a
   clock or `keep!` threw. The timed part still runs, and its value or its throw goes
   on.
2. `lifecycle/judge.clj`:
   1. One `timer` times both the parts and the whole call.
   2. A lost span is counted in the controller's `telemetry-failures`, as a refused
      batch already was (`controller/telemetry-failed!`). The last failure is kept under a new reason, `span-lost`, with
      the span's name.
   3. `span-closed`, the special case from #2852, is gone.

### Decisions

1. A failure to open a span is handled too. The issue names only closing, but the
   clock read at the start failed the call in the same way.
2. A lost span is missing from the batch that `:spans!` receives. Without the call's
   own span there is no summary, so no batch is sent.
3. A clock failure after a grant lookup threw is now counted, not attached to the
   lookup's throwable.
4. A clock that throws an interrupt has the thread's interrupt flag set again at once. Such
   an interrupt comes from whoever wants the judge to stop. So it ends the next pause and
   the call, as it would have without the span.

## Testing Plan

1. `judge_test.clj`: each of the five spans, failing as it opens, closes or is kept.
   Each time the verdict and receipt are those of a run without the failure.
   Nothing is left in flight, the failure is counted, and only that span is missing.
2. An interrupt met as a span closes ends the call as one in the pause does.
3. `latency/interface_test.clj`: the same three failures around one part, one that
   throws included.
4. 21 mutations of the changed lines, all caught.

## Deployment Plan

Merge to main. `latency/timed` has one more argument. The judge is its only caller in
the workspace.

## Related Issues/PRs

1. #2946: the issue.
2. #2852: the first case.

## Checklist

- [x] Added or updated tests.
- [x] No change to a judge call whose spans can all be timed.
