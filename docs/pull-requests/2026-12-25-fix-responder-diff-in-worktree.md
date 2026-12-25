<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): give comment-fix specs the PR diff, capped

## Overview

`mf pr respond` meant to put the PR's diff into every comment-fix spec, but
`fetch-pr-diff` always failed, so no spec has carried one. It now runs
`gh pr diff` in the PR's worktree. A diff over a configured byte cap
(64 KiB as shipped) is cut at a line end, and a marker line names the
bytes kept and the diff's total.

## Motivation

1. `responder-fix/fetch-pr-diff` called
   `(process/sh "gh" "pr" "diff" (str pr-number) :dir worktree-path)`.
   babashka.process 0.5.22 reads options only from a leading map, so
   `:dir worktree-path` became two more arguments, and the command ran in
   the JVM's working directory. `gh` refuses three arguments ("accepts at
   most 1 arg(s), received 3"), `fetch-pr-diff` returned nil, and
   `build-fix-spec` left out its "PR Diff" section. This has been so since
   #495 added the fetch.
2. Turning the diff on unbounded would be a new failure. Each fix spec
   embeds the whole diff, and nothing on the comment-fix path bounds the
   implementer's prompt. N12 §5's `context-budget/assemble-within-budget`
   serves only the planner and the reviewer. The `:comment-fix` workflow
   runs `:implement`, and the implementer's prompt assembly has no budget.
   `phase.file-context` caps files by lines only. So this PR adds a cap for
   the diff, as config per rule 007.

## Changes in Detail

1. `fetch-pr-diff` passes `{:dir worktree-path}` as the leading options
   map.
2. New `responder-fix/bound-diff`: returns the diff unchanged when its
   UTF-8 encoding is within the cap. Otherwise it keeps the longest prefix
   within the cap that ends on a character boundary, then cuts that at its
   last line end, and appends a marker line. `gather-context` applies it
   with `fix-spec-config/max-diff-bytes`.
3. The marker text is `:responder/diff-cut` in the system catalog:
   `[PR diff cut: showing the first {kept} of {total} bytes]`.
4. New `config/pr-lifecycle/fix-spec.edn` ships
   `:pr-lifecycle/fix-spec-max-diff-bytes 65536`. New namespace
   `fix-spec-config` follows #3309's `bounded-git-config`: the fallback
   `default-max-diff-bytes`, the malli schema `FixSpecConfig` (a whole
   number of bytes, at least 1), `configured-max-diff-bytes`, and
   `max-diff-bytes`, which is read and checked when the namespace loads. A
   missing key gives the fallback; an invalid value throws at load.

### Sizing the cap

The cap is sized for a 128,000-token window, the smallest among the GPT-5
and Claude models in `llm/model-catalog.edn` (gpt-5.2 and the gpt-5.x
codex models; the Claude models have 200,000 or more).

1. The planner keeps 50,000 tokens of the window for the agent CLI's own
   prompt and inlines at most half of the rest (`prompts/planner.edn`,
   N12 §5). On a 128,000-token window that is 39,000 tokens.
2. 65,536 bytes is at most 16,384 tokens by the llm component's
   4-characters-per-token estimate (a byte count is never below the
   character count). Code diffs often run nearer 3 characters per token,
   which makes the cap about 21,845 tokens.
3. That leaves 22,616 of the 39,000 tokens at 4 characters per token, or
   about 17,155 at 3, for the comments, the files the spec inlines and the
   implementer's system prompt.

For scale, the squashed diffs of #3345 and #3340 are 37,762 and 64,496
bytes.

## Testing Plan

Run through the shared JVM scheduler with a temporary `MINIFORGE_HOME`,
on the namespaces `fix-spec-config-test`, `responder-fix-diff-test`,
`responder-test`, `responder-fix-read-test`, `policy-eval-responder-test`
and the CLI's `pr-respond-test`. A harness recorded and failed any `gh`
command sent through `babashka.process/shell`, `sh` or `process`.

1. 43 tests, 160 assertions, 0 failures. Zero `gh` commands reached a real
   process.
2. The six new tests take at most 16 ms each (slowest: the reload test),
   so they stay in the brick.
3. Twelve mutants, each written to disk, the namespace reloaded and all six
   namespaces run, then restored. All killed:
   1. `fetch-pr-diff` with the old trailing `:dir`.
   2. `gather-context` without `bound-diff`, and with the fallback constant
      in place of `max-diff-bytes`.
   3. `bound-diff`: no marker (a silent cut); never cutting; `<` for `<=` at
      the boundary; no cut at a line end; no UTF-8 back-off; the marker
      counting the cap instead of the bytes kept.
   4. `fix-spec-config`: the fallback winning over the config; the config
      ignored (`max-diff-bytes` set to the fallback); no schema check.
4. After the mutants, the six namespaces pass again.
5. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` on the four
   Clojure files: no findings.

## Deployment Plan

No migration. After this merges, `mf pr respond` fix specs include the PR
diff, up to 64 KiB. An operator can change the cap in
`config/pr-lifecycle/fix-spec.edn`; an invalid value stops startup.

## Related Issues/PRs

1. #3360 (merged) stopped the responder tests from running the real
   `gh`. This branch was stacked on it and has main merged in.
2. #495 added the PR diff fetch.
3. #3309 (open) uses the same config pattern for the fix path's git
   deadline.
4. The implementer's prompt has no context budget for any input; that is
   traced separately.

## Checklist

1. `gh pr diff` runs in the worktree; a test stub answers only for
   `{:dir worktree}`.
2. A diff over the cap ends with the marker; a diff within it is unchanged.
3. The cap comes from shipped EDN with a malli check at load and a named
   fallback.
4. The marker text comes from the system catalog.
5. New Clojure files carry the Apache 2.0 header.
