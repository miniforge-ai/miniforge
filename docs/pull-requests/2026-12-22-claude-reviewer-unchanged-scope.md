<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): reviewer reads unchanged in-scope files instead of asking for them

## Overview

The reviewer prompt's Scope section now says three things:

1. Code to Review shows only the files the change touched.
2. A file under the scope paths that is not shown was left unchanged, and that
   is not a finding unless the task requires a change in that file.
3. The reviewer can read any file with `context_read`. It should not ask for a
   file to be changed only so that the file appears in the review.

## Motivation

In a dogfood run, the planner listed three event-stream files in a task's scope
that needed no change for the task. Two reviews in a row warned that those files
were "listed in scope but absent from Code to Review" and that the reviewer
"cannot verify" them. The implementer answered by adding a comment to each of
the three files so that they would appear in the next review. The policy check
then denied one of those comments as narration. That denial was the task's
fifth redirect, so the task failed.

The reviewer already runs in a read-only session with `context_read`, `grep`
and `glob` through the MCP context cache (`reviewer/session.clj`). Only the
shed path's file manifest told it so. On the normal path, where file bodies are
inlined, the prompt never named the tool. Neither of those two reviews read a
file: the first made no tool call, and the second called only the Skill tool.

## How this PR was made

The run's log, events and checkpoint bundle showed the chain: the two review
warnings, the comment-only edits in the implementer's last round, and the
policy denial that quotes one of those comments. The fix is a prompt change.
Review input still carries only changed files, and no code path changes.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | The user template's Scope section explains unchanged in-scope files, names `context_read`, and says not to ask for a change only to make a file visible |
| `components/agent/test/ai/miniforge/agent/reviewer/prompts_test.clj` | `build-review-prompt-renders-scope-section-test` checks that a full-body prompt with a scope says unchanged files are not findings, names `context_read`, and does not ask for visibility edits |

## Testing Plan

- `ai.miniforge.agent.reviewer.prompts-test`: 11 tests, 63 assertions,
  0 failures.
- With the `reviewer.edn` change reverted, the three new assertions fail.
- The agent component's 74 test namespaces: 737 tests, 4 failures, all in
  two tests that need a non-root user
  (`capsule-role-file-in-unsearchable-dir-is-not-written-test` and
  `with-session-leaves-out-an-earlier-sessions-role-file-test`). The local
  run was as root, which can read a directory chmod has closed. The same 4
  fail on main as root, and this change does not touch them.
- clj-kondo reports 0 errors and 0 warnings on the changed test file.

## Deployment Plan

No migration. Reviews in runs whose base includes this change get the new
Scope text.

## Related Issues/PRs

- [miniforge-ai/miniforge#3010](https://github.com/miniforge-ai/miniforge/pull/3010)
  made a DAG task with no planned files use its spec's scope, one of the
  sources of the Scope list this prompt renders.

## Checklist

- [x] Tests ship with the code (rule 716)
- [x] Commit under 200 reportable lines; PR under 600
- [x] clj-kondo clean on the changed Clojure file
