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
| `context_cache/read_write.clj` | `write-through!`, the write and cache update both handlers share, and `utf-8-content`. `cached-key` follows the worktree's symlinks before the source root's. `record-names!` keeps the names a path has from both. `named-files` lists the cached files under every name, for a glob. `still-current` says which saved entries a new phase keeps. |
| `context_cache/state.clj` | `cache-key`: the one name the cache has for a file, whatever spelling of its path a call uses. Reads, writes, searches and the loaded cache go through it. `record-name!` keeps the symlinks a file was reached by, and the saved cache holds them for the next phase. |
| `context_cache/search.clj` | A search of one file that was not cached names that file (`rg -H`). A search or listing by glob matches a cached file by its symlinks too. |
| `context_cache/text.clj` | `count-occurrences`. |
| `tool-registry.edn`, `messages/en-US.edn`, `server.clj` | The tool's definition, its answers and its registration. The server learns the worktree before it loads the cache, so that the worktree's links count then too. |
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

The cache kept text under the path as the caller wrote it. When the server reads
one checkout and writes another, a change made as `./a.clj`, or by absolute
path, left the text cached for `a.clj` as it was, and the next edit would copy
from it (found by Copilot).

One name per file must not hide a symlink. With `link.clj -> real.txt`, a read of
`link.clj` is cached as `real.txt`, and a search limited to `*.clj` has to find
it. A symlink that only the worktree has does not resolve in the source root, so
a read of it after an edit looks where the worktree's link leads. Every link a
file was read, searched or changed through is a name a glob can match, whichever
checkout has the link (found by Copilot).

The next phase drops a saved entry whose path has become a symlink. Its old text
would otherwise pass for the text of the file the symlink leads to. It also drops
one that a preloaded path reaches in the worktree, because the preloaded text is
newer. A dropped file is read again when needed (found by Copilot).

A search of one file printed its line number as the path and dropped the text,
because ripgrep names no file when it is given only one. The test for the cache
name found this.

## Known limits

1. `context_read` returns lines without carriage returns, so a multi-line text
   copied from it does not match in a file with CRLF line ends. A single-line
   one does.
2. The recovery turn for an implementer that wrote no files still asks for whole
   files. It may not read, so it cannot copy the exact text an edit needs.
3. Under Cursor, which has no per-call hook, `context_write` can already change
   the session's own config files (#2936). `context_edit` reaches the same
   files and no others.
4. A search runs ripgrep on the source root when the cached files hold no match.
   When the worktree is another checkout, a search for text a change removed
   finds it there. `context_write` has this on main too. Claude and Cursor
   sessions on the host still start the server that way. The branch
   `fix/claude-context-reads-worktree` starts it on the worktree for them too,
   and the search then reads the changed files.

## Testing Plan

1. `context_edit_test`: an edit changes only its place, in a file with CRLF
   lines, text outside ASCII and no final newline. A read or a search after it
   returns the new text, for five spellings of the path and through symlinks. A
   glob that matches only a symlink finds its file, in the next phase as well.
   Each refusal above leaves the file as it was. A file replaced by a symlink
   between phases, and text preloaded through one, read as the current text.
2. `tool_policy_test`, `artifact_session_test`, `claude_hook_settings_test`,
   `hook_eval_test` and `codex_session_integration_test`: the reviewer and
   Codex sessions do not get the tool, and the hook refuses a protected path.
3. These, the implementer's tests and the context server's other tests pass
   under Babashka: 228 tests, 1300 assertions in the last run. CI runs them on
   the JVM.
4. Forty-four breakages: 42 fail a test. One, accepting an empty
   `old_string`, makes the test run loop without end. One, removing the
   OpenCode mapping, changes nothing, because `context_write` grants the same
   permission. Seven more for link names, and seven for loading the cache, each
   fail a test.
5. Not yet checked: whether an implementer picks the tool in a real run. The
   next dogfood run shows it.

## Deployment Plan

None. A session that starts after the merge has the tool.

## Related Issues/PRs

1. #1150 added `context_write`.
2. #2936 is the open issue about Cursor and protected paths.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added, and each seen to fail on a breakage
