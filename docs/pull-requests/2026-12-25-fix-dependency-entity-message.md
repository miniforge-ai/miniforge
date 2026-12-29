<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(web-dashboard): a dependency issue carries its event's text

## Overview

The dashboard's workflow summary lists a workflow's dependency issues,
each built by `dependencies/dependency-entity` from a
`:dependency/health-updated` or `:dependency/recovered` event. It read
the event's text from `:event/message`. Event-stream puts an envelope's
text under `:message` (`core/create-envelope`, and `[:message string?]`
in the event schemas), and nothing sets `:event/message`. So
`:dependency/message` was always nil. It now reads `:message`.

## Motivation

Found while surveying the readers of event text for the event-stream
localization work. The key came in with the feature
(ab8fda248, "surface dependency attribution in workflow UX"), and its
test built the event by hand with `:event/message`, the key the code
read, so the test passed while production events never matched.

## Changes in Detail

1. `web-dashboard` `state/workflows/dependencies.clj`:
   `dependency-entity` reads `(:message event)`.
2. `web-dashboard` `state/workflows_test.clj`:
   `get-workflows-projects-dependency-health-test` takes the event's
   text from event-stream's own constructor,
   `es/dependency-health-updated`, and publishes it under `:message`. It
   checks that the issue's `:dependency/message` is that text.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `ai.miniforge.web-dashboard.state.workflows-test` and
   `ai.miniforge.web-dashboard.views.workflows-test`.
2. A source mutant that restores `(:event/message event)` must fail
   `get-workflows-projects-dependency-health-test`.
3. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Result: the two namespaces ran 12 tests and 53 assertions, with 0
failures and 0 errors; the changed test takes 1 ms or less. The source
mutant fails it (1 failure).

## Deployment Plan

None.

## Related Issues/PRs

1. ab8fda248 added `dependency-entity` and its test.
2. Found during the survey for the event-stream message-catalog work,
   which follows this PR.

Found during this fix, not changed here:

1. The reliability engine, the only producer of these events, publishes
   them with no workflow id (`compound-events/dependency-event` calls
   `create-envelope` with nil, and `engine/emit-dependency-health-events!`
   adds none). The summary drops events without a workflow id
   (`summaries.clj`, `(filter (comp some? wf-id))`). So no production
   dependency event reaches a workflow summary today, and the
   dependency issues this projection builds come only from events that
   carry a workflow id.
2. `views/workflows.clj` `event-message` calls `:event/message` the
   canonical key and `:message` the legacy one. It reads `:message`
   first, so it shows the right text; only its docstring and comments
   are wrong.

## Checklist

- [x] The fix reads the key event-stream sets
- [x] The test takes its text from event-stream's constructor
- [x] clj-kondo clean on changed files
- [x] `bb lint:stratum-files` passes without warn mode
