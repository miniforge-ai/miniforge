<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(mcp-context-server): context_grep also searches files not yet cached

## Overview

`context_grep` searched only the cached files whenever one of them held a match. Matches in files the agent had not
read yet were left out, so the answer looked complete when it was not. It now searches with ripgrep the cached files
and the other files under the source root that are not hidden or git-ignored. It returns at most 250 matching lines
and says how many there were when it shows fewer.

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
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/search.clj` | `grep-with-fallback` becomes `grep-with-union`. It always runs ripgrep, and no longer searches cached text with Java's regex engine. A path or glob picks the cached files searched: a path covers the files at or beneath it, comparing canonical paths as ripgrep resolves the path it is given, and a glob given with it must match too. A file the cache holds under several names is searched once, under a name `cache-stale?` does not prove out of date, then the name the path gives, then the shortest. New `search-place` picks how ripgrep reads each cached file: by name when `read-write/disk-current?` holds, else its cached text on stdin. New `rg-operand` gives ripgrep a file named `-` as `./-`, as ripgrep reads `-` as stdin. ripgrep searches a file it is named even when it is hidden or git-ignored. It is given at most `rg-names-per-call` names at a time. The matches of ripgrep's walk are dropped for the cached files, comparing canonical paths so a file cached under its absolute path or a link is still recognised. Matches from cached files come first, then the others, each by path and line. New `as-named` gives a match from a file ripgrep was named the name the cache holds it under, as `rg-match` drops a leading `./`. It returns `{:matches :total}`, with at most `max-grep-results` matches. ripgrep runs with `--null`, so a file name holding a colon is read whole, with `--crlf`, so a line ends before CR LF, and with `--engine auto`. New `rg-match` reads one line of ripgrep's output. A line with no line number is left out, such as ripgrep's note that a binary file it was given matched; that note used to come back as a match on line 0. It caches the files whose matches it returns that the cache does not hold under any spelling, and records one miss when nothing matches. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache.clj` | `grep-response` takes `{:matches :total}`. When it shows fewer matches than there were, it adds a line saying how many there were and how to narrow the search. The `grep-file` alias is removed. |
| `bases/mcp-context-server/resources/config/mcp-context-server/messages/en-US.edn` | New message `:context/grep-matches-capped`. |
| `bases/mcp-context-server/resources/mcp-context-server/tool-registry.edn` | The `context_grep` description no longer says ripgrep runs only on a cache miss, and says which files ripgrep skips. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/read_write.clj` | `cache-stale?` becomes public, so the search uses the staleness check reads use. New `disk-current?` says whether source-root's file holds the cached text or newer: a regular file changed after the mtime the cache recorded, or at that mtime when writes go to that same file. |
| `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/text.clj` | `grep-file` is removed. Nothing searched with it once ripgrep reads the cached files. |
| `bases/mcp-context-server/test/ai/miniforge/mcp_context_server/context_cache_test.clj` | Seventeen new tests: a cached hidden file is found when its copy is as new as the file, when its cached name is out of date, and when only the cache holds it; a match in an uncached file is found beside a cached match, in order and once each; a cached file is searched once, in its cached text, when the search names no path; a file cached under two names is searched once, by its directory, the directory's absolute path or either name, under the name searched or else the shorter; a path that goes up from a link covers the parent of the link's target, and not a cached file outside it; a file whose shorter name is out of date is searched once, under the other name; a glob that covers only the out-of-date name finds the file's text on disk; a file that changed on disk since it was cached is searched there; an edit written to a separate worktree is found when the unchanged source file has the same mtime; a cached file now replaced by a directory is found in its cached text, and the directory's file once; a repeated search finds the file the first one cached, for a pattern Java's regex engine rejects, reads as other characters, reads `\<` as `<`, reads with a look-ahead ripgrep's own engine rejects, or, with Unicode classes on, matches case-insensitively to letters ripgrep does not fold; a search with no pattern finds nothing, as before; a line with a digit outside ASCII, a line ended by CR LF, a file whose name holds a colon and a file named `-` are each found before and after the file is cached; a search of a binary file by name finds nothing; a repeated glob search finds a file the first one cached; a file cached under its absolute path is not cached again when a glob search finds it on disk; the result cap and its note. `grep-file-test` is removed with `grep-file`. The three existing grep tests now run against an empty temporary source root, so ripgrep cannot search this checkout. The tests share named constants for their line, pattern and paths. |
| `bases/mcp-context-server/test/ai/miniforge/mcp_context_server/context_cache_additional_test.clj` | `grep-file-multiple-matches-test` is removed with `grep-file`. |
| `.github/workflows/ci.yml` | The comment on the ripgrep install step no longer says ripgrep is a fallback. |

- ripgrep reads a cached file by name when the file on disk is a regular file changed since the mtime the cache
  recorded. The file then holds the cached text or newer. Otherwise, as for a name with no recorded mtime, ripgrep
  reads the cached text on stdin. Reads refresh stale entries; searches do not, and the existing edit tests rely on
  that.
- A file on disk with the recorded mtime is read by name only when writes go to that file. A write to a separate
  worktree records the worktree file's mtime, and the unchanged source file can share it to the millisecond.
- A cached name that is now a directory is searched in its cached text. Given a directory, ripgrep would search the
  files in it, which its walk already returns, so each match came back twice.
- ripgrep reads an operand `-` as stdin, even after `--`. A cached file named `-` is given to it as `./-`.
- A search with no path used to return a line once for each name the cache held its file under. It now returns it
  once. A path is resolved as ripgrep resolves it: a link in it is followed, so `link/..` is the parent of the link's
  target.
- A read refreshes only the name it was given, so another name of the same file can keep its earlier content. That
  name is then out of date, and the file is searched under another name or on disk. So text a read just returned is
  found under any glob.
- On main the cache was searched with Java's regex engine, and ripgrep searched the other files with its own. The two
  read many patterns differently, so a search could find other lines once a file was cached. Review rounds on this
  PR found the gaps one at a time.
- Java rejects a named group written `(?P<name>...)`, and ripgrep's own engine rejects look-around and backreferences.
  Java reads `[[:digit:]]` as the characters in `:digit:`, and `\<` as `<` where ripgrep reads a word boundary.
- Java's `\d` and `\w` covered only ASCII, and ripgrep's cover Unicode. With Unicode classes on, Java's
  case-insensitive matching folds `İ` and `ı` to `i`, and ripgrep folds neither.
- Patching each gap made the routing harder to follow. ripgrep now reads every file, cached or not, so a repeated
  search finds what the first one did.
- ripgrep runs with `--engine auto`, which hands a pattern its own engine rejects, such as a look-ahead, to PCRE2.
  Ubuntu's ripgrep, which CI installs, has PCRE2. A ripgrep built without it still rejects such a pattern, and the
  search then finds nothing, in cached files too. On main those patterns found matches only in cached files.
- ripgrep runs with `--crlf`, so `foo$` matches a line ended by CR LF. No line holds a CR in that mode, so a pattern
  holding `\r` finds nothing.
- ripgrep prints each match as name, line number and text, split by colons. A file name holding a colon was cut at
  the colon and its line number read as 0, as on main. ripgrep now ends each name with a NUL byte (`--null`).
- Without the cap, a broad pattern over the whole source root could put thousands of lines in the agent's context.
  It would also cache every file they came from. 250 matches the native Grep tool's default limit. The cap is a
  named constant in `search.clj`; this server has no settings file.
- ripgrep's walk still skips hidden and git-ignored files, as it did when it was the fallback. `.github/` is one such
  directory. A cached file there is still found, as on main: ripgrep is given its name or its cached text.
- ripgrep is given the names of the cached files it searches on disk, 100 to a call. A hundred names of up to 260
  characters, Windows' usual path limit, fit in the 32,767 characters its command line allows.
- A glob is matched against a cached file's whole path, as before. ripgrep matches a glob that has no slash at any
  depth, so `*.clj` reaches `src/a.clj` on disk but not in the cache. That file is searched on disk and found once.
- A path outside the source root still finds nothing, and ripgrep still gets the pattern after `-e` and the path after
  `--`.

## Testing Plan

- All seven `mcp-context-server` test namespaces and the worktree integration test pass: 92 tests, 494 assertions.
  That includes the edit test that caches one file under five names and searches it by each.
- With main's code, 18 assertions fail in 50 tests. The uncached-file, cap, cache-once, directory-path, binary-file
  and cached-directory tests fail. So do the hidden-file test's out-of-date case, the disk-and-cache test's CR LF and
  colon cases, and the repeated-pattern test's look-ahead. That run used the value 250 in place of
  `max-grep-results`, which main does not have. The repeated-glob test and the test of a file cached under its
  absolute path pass on main too.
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
  fails. That test is now the repeated-pattern test's `(?i)^i$` case.
- With the eighth `search.clj`, the hidden-file test fails for each of its three cases, and no other test fails.
- With the ninth `search.clj`, `text.clj` and `context_cache.clj`, only the repeated-pattern test fails, for `\<` and
  for the look-ahead. That is 4 failures in 49 tests.
- With the tenth `search.clj` and `read_write.clj`, only the worktree-edit test, the cached-directory test and the
  disk-and-cache test's `-` case fail: 3 failures in 50 tests. Main's code passes the worktree-edit test and the `-`
  case, as it searched the cached text with Java.
- Earlier versions needed a check that the pattern is a string, or the no-pattern test failed. That check went with
  the Java path. Without a pattern, ripgrep is not started, and the test passes.
- Removing the Java path removed `grep-file`'s three tests, the line-splitting test among them.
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
