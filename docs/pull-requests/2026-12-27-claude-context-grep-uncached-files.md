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
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/search.clj` | `grep-with-fallback` becomes `grep-with-union`. It always runs ripgrep and drops ripgrep's matches from files the cache holds, comparing canonical paths so a file cached under its absolute path is still recognised. Cached matches come first, then the others by path and line. It returns `{:matches :total}`, with at most `max-grep-results` matches. It caches the files whose matches it returns, and records one miss when nothing matches. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache.clj` | `grep-response` takes `{:matches :total}`. When it shows fewer matches than there were, it adds a line saying how many there were and how to narrow the search. |
| `bases/mcp-context-server/resources/config/mcp-context-server/messages/en-US.edn` | New message `:context/grep-matches-capped`. |
| `bases/mcp-context-server/resources/mcp-context-server/tool-registry.edn` | The `context_grep` description no longer says ripgrep runs only on a cache miss, and says which files ripgrep skips. |
| `bases/mcp-context-server/test/ai/miniforge/mcp_context_server/context_cache_test.clj` | Three new tests: a match in an uncached file is found beside a cached match; a cached file is searched in the cache, once; the result cap and its note. The three existing grep tests now run against an empty temporary source root, so ripgrep cannot search this checkout. |
| `.github/workflows/ci.yml` | The comment on the ripgrep install step no longer says ripgrep is a fallback. |

- A cached file whose disk copy differs is searched in the cache, as before. Reads refresh stale entries; searches do
  not, and the existing edit tests rely on that.
- Without the cap, a broad pattern over the whole source root could put thousands of lines in the agent's context.
  It would also cache every file they came from. 250 matches the native Grep tool's default limit. The cap is a
  named constant in `search.clj`; this server has no settings file.
- ripgrep still skips hidden and git-ignored files, as it did when it was the fallback. `.github/` is one such
  directory.
- A path outside the source root still finds nothing, and ripgrep still gets the pattern after `-e` and the path after
  `--`.

## Testing Plan

- All seven `mcp-context-server` test namespaces pass: 78 tests, 449 assertions.
- With main's code, the uncached-file test and the cap test fail. That run used the value 250 in place of
  `max-grep-results`, which main does not have. The test of a file cached under its absolute path passes on main too.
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
