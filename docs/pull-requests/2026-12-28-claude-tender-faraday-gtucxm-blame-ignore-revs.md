<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore: skip the cljfmt reformat in git blame

## Overview

Adds `.git-blame-ignore-revs`, listing `7d81a24c`, the squash commit of #3591 that formatted the repository with
cljfmt. GitHub's blame view then credits the reformatted lines to the commits that wrote them. CONTRIBUTING's Code
Style section points to the file.

**Base branch**: `main` (`7d81a24c`). **Depends on**: nothing.

This doc's name adds `-blame-ignore-revs` to the `pr-documentation` (dewey 721) form, because #3591 used the same
branch on the same day and its doc, `2026-12-28-claude-tender-faraday-gtucxm.md`, already has the plain name.

## Motivation

`7d81a24c` changes 1,356 existing files in whitespace only. Without this file, `git blame` credits every reindented
line to that commit, which hides who wrote the code and why.

## Changes in Detail

- `.git-blame-ignore-revs`: the full id of `7d81a24c`, with comments on how to use the file and what it costs.
- `CONTRIBUTING.md` (Code Style, cljfmt entry): one sentence pointing to the file.

### The cost: #3591 is one squash commit

PR #3591 was reviewed as separate tooling and reformat commits, but it merged as one squash commit. `git blame`
skips all of a listed commit, so the tooling lines it added to files that already existed are credited to older commits.
For example, `bb.edn`'s `fmt:clj:check` task and the `(defn ^{:stratum 1} cljfmt` line in `tasks/fmt.clj` are
credited to older commits that did not write them. #3591 added 155 lines beyond whitespace to the 8 files the file's
comment lists; with the file, 118 of them are credited to older commits, and the other 37 stay on `7d81a24c` because
git finds no older line to credit. Files that #3591 created (`.cljfmt.edn`, `tasks/fmt/cljfmt.edn`,
`development/test/fmt_test.clj`, its PR doc) stay credited to `7d81a24c` for the same reason.

So the file trades 118 misattributed tooling lines in 8 files for correct attribution in 1,356 files. Plain
`git blame`, without the file, still shows the true commit for those lines.

## Claims and where they were checked

| Claim | Checked by |
|-------|------------|
| `7d81a24c` changes 1,356 existing files in whitespace only | each modified file at `7d81a24c^` and `7d81a24c` compared with whitespace removed |
| It changes 8 existing files beyond whitespace, the ones the file lists | the same comparison: `.github/workflows/ci.yml`, `CONTRIBUTING.md`, `agents.md`, `bb.edn`, `docs/development-guidelines.md`, `tasks/config/bb-tasks/messages/system.edn`, `tasks/fmt.clj`, `tasks/staged.clj` |
| Reformatted lines are credited to older commits with the file | `git blame --ignore-revs-file .git-blame-ignore-revs` on `components/adapter-claude-code/test/ai/miniforge/adapter_claude_code/interface_test.clj`: 251 lines to `9abaaf47`, against 249 and 2 to `7d81a24c` without it |
| Tooling lines in existing files are credited to older commits | the same blame on `bb.edn` (`fmt:clj:check`) and `tasks/fmt.clj` (`defn cljfmt`) |
| 155 added tooling lines in those 8 files; 118 move to older commits, 37 stay | `git diff -w --ignore-blank-lines --numstat` of `7d81a24c`, and lines blamed to `7d81a24c` in each of the 8 files with and without the file |
| New files stay credited to `7d81a24c` | the same blame on `.cljfmt.edn`: all 13 lines |
| git reads the file, comments included | the blames above, run with this file |
| Setting `blame.ignoreRevsFile` makes `git blame` fail where the file is absent | git 2.43.0, on a checkout without the file: `fatal: could not open object name list: .git-blame-ignore-revs`, exit 128, also with `--ignore-revs-file ""` |
| GitHub's blame view reads `.git-blame-ignore-revs` at the repository root | The operator opened GitHub's blame view of `components/adapter-claude-code/test/ai/miniforge/adapter_claude_code/interface_test.clj` on this branch, and it showed the notice that it ignores the file's revisions. This session cannot reach github.com's web pages. |

## Testing Plan

- The blames in the table, run with and without the file.
- GitHub's blame view of a reformatted file on this branch, opened by the operator: it shows the ignored-revisions
  notice.
- `bb pre-commit` passes.

## Deployment Plan

None. GitHub reads the file once it is on `main`. Locally, pass it with `--ignore-revs-file`.

## Related Issues/PRs

- #3591: the cljfmt adoption, squash-merged as `7d81a24c`.

## Checklist

- [x] `.git-blame-ignore-revs` lists `7d81a24c` by its full id
- [x] The file says what skipping the squash commit costs
- [x] CONTRIBUTING points to the file
