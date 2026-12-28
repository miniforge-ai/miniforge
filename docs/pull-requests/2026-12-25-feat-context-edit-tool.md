<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(agent): agents can edit part of a file through the context server

**Branch:** `feat/context-edit-tool`
**Base:** `main`

## Overview

The context server has a new tool, `context_edit`. It replaces the one place a
text occurs in a file and leaves the rest of the file as it is. The implementer
is told to use it for files that exist, and to keep `context_write` for new
files and full rewrites.

## Motivation

The implementer cannot use native `Read`, so native `Edit` refuses every file
that exists. `context_write` was the one write tool that worked on them, and it
takes the whole file. To add one line, an agent had to retype the file.

In a dogfood run on 2026-12-25 the implementer added one optional key to
`worker_model/hosted.clj` that way. The file it wrote back had a parenthesis
moved in a function it was not asked to change:

```clojure
;; before
(claim! current (partial permit #(and (current?) (locks-current?))
                         (:grant/expires-at current)))
;; after
(claim! current (partial permit #(and (current?) (locks-current?)))
                (:grant/expires-at current))
```

The file still parses, so the syntax and lint gates passed. Verify then failed
with 76 test failures, after 8.8 minutes, and the implementer started again. It
found the parenthesis, retyped the file, and left out a closing one elsewhere.

## Changes in Detail

| File | Change |
|------|--------|
| `mcp_context_server/context_cache.clj` | `handle-context-edit`. `with-write-target` holds the path check and the error response that `handle-context-write` had, and both use it. |
| `context_cache/read_write.clj` | `write-through!`, the write and cache update both handlers share, `hard-linked?` and `utf-8-content`. |
| `context_cache/state.clj` | Two docstrings name the new tool. |
| `context_cache/search.clj` | A search of one file that was not cached names that file (`rg -H`). |
| `context_cache/text.clj` | `count-occurrences`. |
| `tool-registry.edn`, `messages/en-US.edn`, `server.clj` | The tool's definition, its answers and its registration. |
| `agent/tool-policy.edn` | Each role that has `context_write` has `context_edit`. The hook checks its path the same way, and OpenCode maps it to the same permission. |
| `agent/tool_policy.clj` | Codex sessions do not get it, for the reason they do not get `context_write`. |
| `artifact_session/cli_config.clj` | Sessions are offered it. |
| `prompts/implementer.edn` | Says which tool to use for which file, and why. |

The edit writes nothing, and says why, when:

1. The text does not occur in the file, or occurs more than once. The answer
   gives the number of places.
2. There is no file at the path, or it is not UTF-8 text. Decoding other bytes
   would change parts of the file nobody edited.
3. The path leads out of the worktree.
4. The new text is the same as the old.
5. The file has other hard links. A write changes the file under those names too,
   and one of them can lie outside the worktree. `context_write` had this gap on
   main, and refuses such a file now as well (found by Copilot).

The cache keeps a file's text under each path it was read by. A change made as
`./a.clj`, by absolute path or through a symlink left the text cached for `a.clj`
as it was, and the next edit would copy from it (found by Copilot).
`write-through!` therefore updates every cached path that leads to the changed
file.

A search of one file printed its line number as the path and dropped the text,
because ripgrep names no file when it is given only one. A test for the cached
paths found this.

## Known limits

1. `context_read` returns lines without carriage returns, so a multi-line text
   copied from it does not match in a file with CRLF line ends. A single-line
   one does.
2. The recovery turn for an implementer that wrote no files still asks for whole
   files. It may not read, so it cannot copy the exact text an edit needs.
3. Under Cursor, which has no per-call hook, `context_write` can already change
   the session's own config files (#2936). `context_edit` reaches the same
   files and no others.
4. Codex gets neither write tool. Miniforge gives it the server and the list of
   allowed tools on the command line. The session also writes a server entry
   without such a list to `.codex/config.toml`, but Codex does not load it: it
   reads that file only in a project its user has trusted, and miniforge runs
   Codex with `--ignore-user-config`, which skips the setting. Checked with
   codex-cli 0.179.0 in a repository marked trusted: with that flag the file's
   server does not start, and without it the server does.

## Testing Plan

1. `context_edit_test`: an edit changes only its place, in a file with CRLF
   lines, text outside ASCII and no final newline. After an edit made by any of
   five names of a file, one of them a symlink, a read and a search by each name
   return the new text. So does a read when the source root is another checkout.
   A file that another program changes after the edit is read again. Each
   refusal above leaves the file as it was.
2. `tool_policy_test`, `artifact_session_test`, `claude_hook_settings_test`,
   `hook_eval_test` and `codex_session_integration_test`: the reviewer and
   Codex sessions do not get the tool, and the hook refuses a protected path.
3. `context_read_root_integration_test`: with the source root and the worktree
   apart, a change made by `context_edit` or `context_write` is what each
   backend's server then reads, by a name the session has not used before, and
   finds with a search. This runs on #3433, which main now has.
4. Under Babashka the context server's tests pass (70 tests, 310 assertions), and
   so do the agent's session, policy and implementer tests with `hook_eval_test`
   (276 tests, 1499 assertions), except one. It is in
   `artifact_session_error_test`, which this PR does not change, and it fails
   there on main's code too. CI runs all of them on the JVM.
5. Twenty-five breakages: 24 fail a test. Ten are in `write-through!` and the
   search, and thirteen in the write checks, the edit's registration and the
   roles that get it. Two are for the combined test: servers that read the
   source root, and a change that reaches the cache but not the file. The one
   that fails no test, accepting an empty `old_string`, makes the test run loop
   without end.
6. Not yet checked: whether an implementer picks the tool in a real run. The
   next dogfood run shows it.

## Deployment Plan

None. A session that starts after the merge has the tool.

## Related Issues/PRs

1. #1150 added `context_write`.
2. #2936 is the open issue about Cursor and protected paths.
3. #3433, merged, has every host session's server read the worktree.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
