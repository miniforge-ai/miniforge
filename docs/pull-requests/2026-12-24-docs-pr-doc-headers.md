<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(PR): give 26 PR docs the 810 header

## Overview

Rule 810 (`project/header-copyright`, pinned at 06b17cf) requires its
template header on every `docs/**/*.md` file, with the owner's email.
26 PR docs on main fail it. This PR gives each the template:

```text
<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
```

Only header lines change.

## Motivation

The compliance scanner reports these 26 files as 810 violations on
main. 22 of them have a header without the email, in three forms: no
Author line (14), `Author: Christopher Lester` (5), and the same lines
unindented (3). Four have no header.

## Changes in Detail

1. The 22 docs with a header: the block from `<!--` to `-->` is
   replaced by the template. The blank line and title after it are
   kept.
2. The four docs without one: the template and a blank line are put
   before the title.

Every diff hunk is in a file's first six lines, and no line outside the
header block changes.

## Testing Plan

1. The compliance scanner (`compliance-scanner/scan` with only
   `:std/header-copyright`, the standards exported from 06b17cf) on a
   pristine main worktree and on this branch: 26 violations on main, 0
   here, counting this doc.
2. markdownlint passes on the 26 files.

Results, both trees at main's d901ff9c1: the scanner read 8090 files in
each and refused none. Main had 26 violations, all of them these 26
docs; this branch has 0. markdownlint reports nothing on the 26 files
or this doc.

## Deployment Plan

Documentation only.

## Related Issues/PRs

1. `fix/clojure-source-headers`: the same header rule for the Clojure
   sources that lack it, which 810's globs do not cover today.
2. Left as they are: two other PR docs on main fail markdownlint,
   `2026-08-12-claude-miniforge-ci-test-break.md` (MD018, line 40) and
   `2026-08-18-refactor-split-cli-worktree-top.md` (MD013, line 37).
   They are not among the 26 and this PR does not change them.

## Checklist

1. [x] Only header lines change.
2. [x] markdownlint passes on the changed files.
3. [ ] Scanner results recorded above.
