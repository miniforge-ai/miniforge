<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(mcp-context-server): context_grep also searches files not yet cached

## Overview

`context_grep` searched only the cached files whenever one of them held a match. Matches in files the agent had not
read yet were left out, so the answer looked complete when it was not. It now searches the cached files and, with
ripgrep, the other files under the source root that are not hidden or git-ignored. It returns at most 250 matching
lines and says how many there were when it shows fewer.

Base branch: `main`.

## Motivation

- `context_read` caches each file it reads. After an agent reads a file, a search for a name in that file matched in
  the cache, and ripgrep never ran.
- Searching for a name's callers or writers after reading the file that defines or reads it is the common case. The
  search then found only that file and the others already read.
- The reviewer may not call the native Grep tool, so `context_grep` is its only search. The reviewer-planner prompt
  tells it to find callers, imports and references with `context_grep`.
- A reviewer that reads a changed file and then searches for its callers can conclude there are none. A planned
  reviewer check that looks for the code writing a key the change reads depends on this search too.
- `context_glob` already unions the cache with a walk of the source root. Grep now does the same.

## Changes in Detail

| File | Change |
|------|--------|
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/search.clj` | `grep-with-fallback` becomes `grep-with-union`. It always runs ripgrep. A path or glob picks the cached files searched in the cache: a path covers the files at or beneath it, comparing canonical paths as ripgrep resolves the path it is given, and a glob given with it must match too. A file the cache holds under several names is searched once, under the name the path gives when it is one of them, else under the shortest, with the content the cache stored last under any of them. A pattern Java's regex engine rejects skips the cache, and ripgrep searches every file. ripgrep's matches are dropped only for those files, comparing canonical paths so a file cached under its absolute path or a link is still recognised. Cached matches come first, then the others by path and line. It returns `{:matches :total}`, with at most `max-grep-results` matches. It caches the files whose matches it returns that the cache does not hold under any spelling, and records one miss when nothing matches. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache.clj` | `grep-response` takes `{:matches :total}`. When it shows fewer matches than there were, it adds a line saying how many there were and how to narrow the search. |
| `bases/mcp-context-server/resources/config/mcp-context-server/messages/en-US.edn` | New message `:context/grep-matches-capped`. |
| `bases/mcp-context-server/resources/mcp-context-server/tool-registry.edn` | The `context_grep` description no longer says ripgrep runs only on a cache miss, and says which files ripgrep skips. |
| `bases/mcp-context-server/test/ai/miniforge/mcp_context_server/context_cache_test.clj` | Ten new tests: a match in an uncached file is found beside a cached match, in order and once each; a cached file is searched in the cache, once, when the search names no path; a file cached under two names is searched in the cache once, by its directory, the directory's absolute path or either name, under the name searched or else the shorter; a path that goes up from a link covers the parent of the link's target, and not a cached file outside it; a file whose shorter name holds its earlier content is searched under its newest content; a repeated search for a pattern Java rejects finds the file the first one cached; a search with no pattern finds nothing, as before; a repeated glob search finds a file the first one cached; a file cached under its absolute path is not cached again when a glob search finds it on disk; the result cap and its note. The three existing grep tests now run against an empty temporary source root, so ripgrep cannot search this checkout. The tests share named constants for their line, pattern and paths. |
| `.github/workflows/ci.yml` | The comment on the ripgrep install step no longer says ripgrep is a fallback. |

- A cached file the path and glob cover is searched in the cache even when its disk copy differs, as before. Reads
  refresh stale entries; searches do not, and the existing edit tests rely on that.
- A search with no path used to return a line once for each name the cache held its file under. It now returns it
  once. A path is resolved as ripgrep resolves it: a link in it is followed, so `link/..` is the parent of the link's
  target.
- A read refreshes only the name it was given. When a file's names hold different contents, the search uses the one
  with the newest mtime the cache recorded. Text a read just returned is then found.
- The cached files are searched with Java's regex engine and ripgrep with its own. ripgrep reads some patterns Java
  rejects, such as a named group written `(?P<name>...)`. For those, the cache is skipped, so a repeated search still
  finds what the first one did. A missing pattern counts as one Java rejects, so it still finds nothing.
- Without the cap, a broad pattern over the whole source root could put thousands of lines in the agent's context.
  It would also cache every file they came from. 250 matches the native Grep tool's default limit. The cap is a
  named constant in `search.clj`; this server has no settings file.
- ripgrep still skips hidden and git-ignored files, as it did when it was the fallback. `.github/` is one such
  directory.
- A glob is matched against a cached file's whole path, as before. ripgrep matches a glob that has no slash at any
  depth, so `*.clj` reaches `src/a.clj` on disk but not in the cache. That file is searched on disk and found once.
- A path outside the source root still finds nothing, and ripgrep still gets the pattern after `-e` and the path after
  `--`.

## Testing Plan

- All seven `mcp-context-server` test namespaces and the worktree integration test pass: 87 tests, 468 assertions.
  That includes the edit test that caches one file under five names and searches it by each.
- With main's code, the uncached-file, cap, cache-once and directory-path tests fail: 6 failures in 41 tests. That
  run used the value 250 in place of `max-grep-results`, which main does not have. The repeated-glob test and the
  test of a file cached under its absolute path pass on main too.
- With this PR's first `search.clj`, the cache-once, repeated-glob and directory-path tests fail: 4 failures in 41
  tests. CI's Test job also caught its regression in the worktree integration test. After an edit, a search of `.`
  missed the new text. That test fails with the first `search.clj` and passes now.
- With the second `search.clj`, which compared paths with `.` and `..` taken out of the string, only the link test
  fails.
- With the third `search.clj`, the newest-content and repeated-pattern tests fail, and no other.
- Without the check that the pattern is a string, the no-pattern test fails.
- The first commit's hermetic tests pass on main's code.
- clj-kondo reports no new findings in the changed files, and stratum-lint leaves them unchanged.
- The pre-commit hook passed for each commit.

## Deployment Plan

None. Agents get the new search on their next run.

## Related Issues/PRs

A reviewer prompt change that asks for the code writing each key a change reads will follow. It relies on this search
finding files the reviewer has not read.

## Checklist

- [x] The new test fails without the change and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
