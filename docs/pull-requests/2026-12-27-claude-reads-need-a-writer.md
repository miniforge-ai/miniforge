<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): a read that no code writes is a blocking review issue

## Overview

The reviewer prompt gains one item in its list of recurring miniforge defects. A change may add a read of a key, a
nested path or a value's shape that the repository produces elsewhere. The reviewer then finds what writes it outside
tests. If nothing does, or the writer uses another key, nesting or shape, the issue is blocking. The implementer prompt
gains the matching instruction: use the shape the producing code writes, in the code and in its test inputs.

Base branch: `main`.

## Motivation

- Two dogfood runs passed every gate with code that cannot run outside its own tests. Implement, verify and review
  each approved the work.
- In the more recent run, a new review verdict was meant to fire on a degraded implement handoff. Its predicate reads
  `:error/type` from the entries of `[:phase :phase/gate-failures]`.
  - The handoff gate in `reviewer/gates.clj` writes its error with `loop/make-error`. That gives
    `{:code :degraded-implement-handoff :message ...}`, with no `:error/type`.
  - That gate runs inside the reviewer agent, so its result lands in the review artifact's `:review/gate-results`.
    `:phase/gate-failures` holds only the review phase's own gates, `:review-approved`, `:quality-check` and
    `:policy-review`.
  - The rejection details read a `:scope-deviations` key from a gate error and `:artifact/path` from the review
    artifact. `make-error` gives a gate error only `:code`, `:message` and `:location`. The handoff gate uses
    `:scope-deviations` as an error's `:code` and puts the paths in its message. Nothing puts `:artifact/path` on a
    review artifact.
- The run's tests built every input by hand in the shape the new code expected, so they passed. In production the
  verdict could never be chosen.
- The earlier run had the same failure. Three of the four fields it wired came from keys that no producer writes.
- No gate looks for this. Tests cannot catch it when they build the input themselves, and the reviewer prompt did not
  ask for the producer.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/reviewer.edn` | Adds "A read with no writer" to the recurring miniforge defects. For each read the change adds, the reviewer searches source and resource files with `context_grep` for what writes it outside tests. A missing writer, or a different key, nesting or shape, is `:blocking` even when the tests pass. The issue names the writer found, or says none was found. Input from outside the repository, such as user config or an external API, is out of the check. |
| `components/agent/resources/prompts/implementer.edn` | Adds an item under Testing Awareness. Code that reads data the repository produces uses the exact key, nesting and value shape its writer uses. The implementer finds the writer in the 'Existing Files' section, or reads it within the Turn Budget's reads. Test inputs are built by calling that code, or copy its shape. |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | New test `test-prompts-trace-a-read-to-its-writer`. It checks the implementer instruction, the reviewer's blocking rule and the reviewer's exemption for outside input. |

- The new reviewer item sits with the other defects that static tools miss, such as present-nil map access and
  record-before-signal.
- The item names `context_grep` because the reviewer may not call the native Grep tool. It depends on
  `context_grep` searching files the reviewer has not read, which #3584 added.
- Without the exemption, the check could block a read of a field from user config or an API response. No code in the
  repository writes those.
- The implementer's Turn Budget asks for writing first and allows at most 3 reads before it. The new item names the
  'Existing Files' section first, so it usually needs no extra read.
- `:prompt/version` is unchanged in both prompts. Most earlier prompt fixes left it alone, and no code reads it.

## Testing Plan

- `prompts-test` passes with the new test.
- With main's prompts and the new test, all three new assertions fail.
- clj-kondo reports no errors or warnings on the changed test file, and stratum-lint leaves it unchanged.
- The pre-commit hook passed for the commit.

## Deployment Plan

None. The prompts load from resources on the next run.

## Related Issues/PRs

- An earlier prompt fix in the same style requires a cited source for any claimed exemption. It is in
  `docs/pull-requests/2026-12-10-claude-no-uncited-exemptions.md`.
- The degraded-handoff verdict work from the dogfood run is not landed. It needs a predicate over the reviewer's
  `:review/gate-results` and the implement artifact's `:code/scope-deviations`.

## Checklist

- [x] The new test fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
