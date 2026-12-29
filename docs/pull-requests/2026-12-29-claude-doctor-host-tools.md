<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): mf doctor names a git without --no-lazy-fetch and a missing ripgrep

## Overview

`mf doctor` gets two optional checks, after the ones it has. One runs `git --no-lazy-fetch version`, the other
`rg --version`. A failed one shows the command's outcome and one line on what does not work without it. Both are
optional, so `mf doctor` still exits 0 when only they fail.

Base branch: `main`.

## Motivation

- The PR fix loop and `pr-lifecycle.branch-rebase` push with `release-executor.git/push-commit!`, which gives git the
  global option `--no-lazy-fetch` (`store-args`). Git has the option from 2.45 (its 2.45.0 release notes). An older git
  exits 129 with `unknown option: --no-lazy-fetch`, and neither push happens.
- `context_grep` in the MCP context server searches with ripgrep (`shell-grep` in
  `mcp-context-server.context-cache.search`). Without `rg` on PATH it finds nothing.
- Dogfood runs on a host with git 2.43 failed in verify on miniforge's own tests of that push, and `mf doctor` passed
  that host.
- What the new rows let the user do (UI-030): see before a run what will not work on this host, and what to install.
  That is PR fixes that cannot be pushed, or agents' `context_grep` searches that come back empty.

## Changes in Detail

| File | Change |
|------|--------|
| `bases/cli/src/ai/miniforge/cli/main/commands/doctor/checks.clj` | `command-spec` takes `:required?`, true by default. New `git-lazy-fetch-spec` and `ripgrep-spec` build the two checks with `:required?` false; `command-check-specs` ends with them. |
| `bases/cli/resources/config/cli/messages/en-US.edn` | The two labels and the two lines on what does not work. |
| `bases/cli/test/ai/miniforge/cli/main/commands/doctor/host_tools_check_test.clj` | New tests. They stub `checks/run-command`, so they pass on a host with an old git and no ripgrep. |
| `work/done/doctor-git-option-and-ripgrep.spec.edn` | The spec, moved from `work/` now that it is done. |

- A miniforge run wrote the first version of this change from the spec. Review then fixed three things:
  - The ripgrep line said `context_grep` finds nothing only in files the agent has not read. That was the spec's
    claim, and it is wrong on main. Since #3584, cached files are also searched with `rg`: `grep-with-union` sends
    every search through `shell-grep`. Without `rg`, `context_grep` finds nothing at all. The line now says so and
    names the remedy.
  - The test file had each layer heading twice; the second copy is removed.
  - The test namespace docstring no longer describes the change's history.
- The spec makes ripgrep optional because "a search of cached files needs no ripgrep". That premise no longer holds.
  The check stays optional, as the spec asks: making it required would change `mf doctor`'s exit code on hosts that
  pass today. Whether it should be required is a separate decision.
- The ripgrep line names `context_grep`, an internal tool name (rule 060, UI-011). It stays, because the spec's
  acceptance criterion asks for it and the operator sees that name in run transcripts.

## Testing Plan

- The new tests and the two other doctor test namespaces pass together: 15 tests, 61 assertions.
- On main the new tests do not compile: `git-lazy-fetch-spec` and `ripgrep-spec` do not exist.
- `bb miniforge doctor` ran on a host with git 2.43 and ripgrep 14.1.0. The git row shows as a failed optional check
  (`git exited 129: unknown option: --no-lazy-fetch`) with its line, and the ripgrep row as passed.
- clj-kondo, cljfmt and stratum-lint are clean on the changed Clojure files.

## Deployment Plan

None. The checks appear in the next `mf doctor`.

## Related Issues/PRs

None.

## Checklist

- [x] The new tests fail without the change and pass with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
