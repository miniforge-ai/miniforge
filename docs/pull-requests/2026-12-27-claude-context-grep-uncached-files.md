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
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/search.clj` | `grep-with-fallback` becomes `grep-with-union`. It always runs ripgrep. A path or glob picks the cached files searched in the cache: a path covers the files at or beneath it, comparing canonical paths as ripgrep resolves the path it is given, and a glob given with it must match too. A file the cache holds under several names is searched once, under a name `cache-stale?` does not prove out of date, then the name the path gives, then the shortest. New `search-place` picks how each cached file is searched. It is searched in the cache with Java's regex engine unless its name is out of date or the pattern is one Java reads differently: one Java rejects, one holding a POSIX class such as `[:digit:]`, or one that turns on case-insensitive matching. Otherwise ripgrep searches it: by name when its file on disk is no older than the cached copy, else its cached text on stdin. ripgrep searches a file it is named even when it is hidden or git-ignored. The matches of ripgrep's walk are dropped for the cached files, comparing canonical paths so a file cached under its absolute path or a link is still recognised. Cached matches come first, then the others by path and line. It returns `{:matches :total}`, with at most `max-grep-results` matches. ripgrep runs with `--null`, so a file name holding a colon is read whole, and with `--crlf`, so a line ends before CR LF as it does in the cache. New `rg-match` reads one line of ripgrep's output. A line with no line number is left out, such as ripgrep's note that a binary file it was given matched; that note used to come back as a match on line 0. It caches the files whose matches it returns that the cache does not hold under any spelling, and records one miss when nothing matches. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache.clj` | `grep-response` takes `{:matches :total}`. When it shows fewer matches than there were, it adds a line saying how many there were and how to narrow the search. |
| `bases/mcp-context-server/resources/config/mcp-context-server/messages/en-US.edn` | New message `:context/grep-matches-capped`. |
| `bases/mcp-context-server/resources/mcp-context-server/tool-registry.edn` | The `context_grep` description no longer says ripgrep runs only on a cache miss, and says which files ripgrep skips. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/read_write.clj` | `cache-stale?` becomes public, so the search uses the staleness check reads use. New `disk-current?` says whether the file on disk is no older than the mtime the cache recorded. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/text.clj` | `grep-file` splits a file into lines as ripgrep does: a blank line at the end of a file is a line, and an empty file has none. New `compile-pattern` compiles a pattern for the cache with Java's Unicode character classes. `grep-file` and the search's pattern check both use it. |
| `bases/mcp-context-server/test/ai/miniforge/mcp_context_server/context_cache_test.clj` | Seventeen new tests: a cached hidden file is found when the pattern skips the cache, when its cached name is out of date, and when only the cache holds it; a match in an uncached file is found beside a cached match, in order and once each; a cached file is searched in the cache, once, when the search names no path; a file cached under two names is searched in the cache once, by its directory, the directory's absolute path or either name, under the name searched or else the shorter; a path that goes up from a link covers the parent of the link's target, and not a cached file outside it; a file whose shorter name is out of date is searched once, under the other name; a glob that covers only the out-of-date name finds the file's text on disk; a file that changed on disk since it was cached is searched there; a repeated search for a pattern Java rejects or reads as other characters finds the file the first one cached; a repeated case-insensitive search finds only the letters ripgrep folds; a blank line at the end of a file is found, and an empty file has no line; a search with no pattern finds nothing, as before; a line with a digit outside ASCII, a line ended by CR LF, and a file whose name holds a colon are each found on disk and then in the cache; a search of a binary file by name finds nothing; a repeated glob search finds a file the first one cached; a file cached under its absolute path is not cached again when a glob search finds it on disk; the result cap and its note. The three existing grep tests now run against an empty temporary source root, so ripgrep cannot search this checkout. The tests share named constants for their line, pattern and paths. |
| `.github/workflows/ci.yml` | The comment on the ripgrep install step no longer says ripgrep is a fallback. |

- A cached name the path and glob cover is searched in the cache unless `cache-stale?` proves it out of date. That
  holds when the cache recorded an mtime for it and the file on disk is newer. ripgrep then searches the file on disk.
  A name with no recorded mtime is still searched in the cache when its disk copy differs, as before. Reads refresh
  stale entries; searches do not, and the existing edit tests rely on that.
- A search with no path used to return a line once for each name the cache held its file under. It now returns it
  once. A path is resolved as ripgrep resolves it: a link in it is followed, so `link/..` is the parent of the link's
  target.
- A read refreshes only the name it was given, so another name of the same file can keep its earlier content. That
  name is then out of date, and the file is searched under another name or on disk. So text a read just returned is
  found under any glob.
- The cached files are searched with Java's regex engine and ripgrep with its own. ripgrep reads some patterns Java
  rejects, such as a named group written `(?P<name>...)`. Java compiles a POSIX class such as `[[:digit:]]` but reads
  it as a set of the characters in `:digit:`. For both, ripgrep searches the cached files too, so a repeated search
  still finds what the first one did. A missing pattern counts as one Java rejects, so it still finds nothing.
- Java's case-insensitive matching folds `İ` and `ı` to `i`, and ripgrep folds neither. So `(?i)^i$` matched all
  three in the cache and only `i` on disk. A pattern that turns on case-insensitive matching, as `(?i)` and
  `(?mi:...)` do, skips the cache. The check reads any flag group holding `i`, so a few patterns reach ripgrep that
  did not need to. Those searches are slower, not wrong.
- ripgrep's `\d` and `\w` cover Unicode, and Java's covered only ASCII. A line with a digit outside
  ASCII matched `\d` on disk but not in the cache. The cache now compiles patterns with Java's Unicode character
  classes, as ripgrep reads them.
- The cache drops the CR before each LF, so `foo$` matched a line ended by CR LF in the cache and not on disk.
  ripgrep now runs with `--crlf`, which ends a line before CR LF. It refuses a pattern holding `\r` in that mode, so
  such a search finds nothing on disk. The cache's lines never held a CR before LF either.
- ripgrep prints each match as name, line number and text, split by colons. A file name holding a colon was cut at
  the colon and its line number read as 0, as on main. ripgrep now ends each name with a NUL byte (`--null`).
- Java's engine still reads some patterns ripgrep refuses, such as look-around and backreferences. Those find
  matches only in cached files, as on main.
- The cache split a file into lines with `split-lines`, which drops blank lines at the end. ripgrep reports them, so
  a search for an empty line found them on disk and not in the cache. Lines are now split as ripgrep splits them.
- Without the cap, a broad pattern over the whole source root could put thousands of lines in the agent's context.
  It would also cache every file they came from. 250 matches the native Grep tool's default limit. The cap is a
  named constant in `search.clj`; this server has no settings file.
- ripgrep's walk still skips hidden and git-ignored files, as it did when it was the fallback. `.github/` is one such
  directory. A cached file there is still found, as on main: ripgrep is given its name or its cached text.
- ripgrep is given the name of each cached file it searches on disk, all in one command. On Windows a command line
  holds at most 32,767 characters, so a search naming hundreds of cached files there finds none of their matches.
- A glob is matched against a cached file's whole path, as before. ripgrep matches a glob that has no slash at any
  depth, so `*.clj` reaches `src/a.clj` on disk but not in the cache. That file is searched on disk and found once.
- A path outside the source root still finds nothing, and ripgrep still gets the pattern after `-e` and the path after
  `--`.

## Testing Plan

- All seven `mcp-context-server` test namespaces and the worktree integration test pass: 94 tests, 491 assertions.
  That includes the edit test that caches one file under five names and searches it by each.
- With main's code, the uncached-file, cap, cache-once, directory-path and line-splitting tests fail: 8 failures in 47
  tests. That
  run used the value 250 in place of `max-grep-results`, which main does not have. The repeated-glob test and the
  test of a file cached under its absolute path pass on main too.
- With this PR's first `search.clj`, the cache-once, repeated-glob and directory-path tests fail: 4 failures in 41
  tests. CI's Test job also caught its regression in the worktree integration test. After an edit, a search of `.`
  missed the new text. That test fails with the first `search.clj` and passes now.
- With the second `search.clj`, which compared paths with `.` and `..` taken out of the string, only the link test
  fails.
- The current-name, out-of-date-name and changed-file tests are the out-of-date tests. They pass with main's code.
- With the third `search.clj`, the repeated-pattern test and the out-of-date tests fail, and no other.
- With the fourth `search.clj`, only the out-of-date tests fail.
- With the fifth `search.clj` and `text.clj`, the repeated-pattern test fails for its POSIX class, and the
  line-splitting test fails. No other test fails.
- The repeated-pattern test clears the cache before each pattern. Without that, the second pattern's search found
  the first pattern's cached file out of date, used ripgrep, and passed with the fifth `search.clj`.
- With the sixth `search.clj` and `text.clj`, the new disk-and-cache test fails for each of its three cases, and
  the binary-file test fails. No other test fails.
- With the seventh `search.clj`, the case-insensitive repeat test fails at its repeated search, and no other test
  fails.
- With the eighth `search.clj`, the hidden-file test fails for each of its three cases, and no other test fails.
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
