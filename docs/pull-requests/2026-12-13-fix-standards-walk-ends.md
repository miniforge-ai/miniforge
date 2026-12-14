<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(policy-pack): directory links that loop end when rules are read

## Overview

Compiling a standards directory, or loading a pack's `rules/`, now reads each real
directory once. Closes #2982.

## Motivation

Both used `file-seq`, which follows directory links. With two links back into the
directory, the tree doubles at each level, so the walk does not finish in practice. With
one such link, the walk ends at the operating system's link limit. The compiler then
sees every file many times and refuses the directory for duplicate names.

## Layer

`knowledge` and `policy-pack`, where each reads rule files from disk.

## Changes in Detail

1. `knowledge`: new `files-under`. It follows links, and skips a directory it has read
   under another path. It finds files in the same order as `file-seq`.
2. `policy-pack`: `compile-standards-pack` and `find-rule-files` use it.
3. `algorithms/interface.clj`: layer headings and metadata only, which the commit hook
   adds. An earlier commit of this PR had the walk there.

### Decisions

1. **Links are still followed.** The issue offers not following them, or refusing them. A
   standards directory may link a shared folder of rules, which works today. Leaving it
   out would drop its rules without a word.
2. **Linked files are unchanged.** Two files with one name are still refused, links
   included.
3. **The order is unchanged.** When two rules of a pack have one id, the last one found
   counts. Sorting the files could change which one that is.
4. **A directory is known by the system's key for it** (device and inode), as Java's own
   tree walk does. Its real path is used where there is no key, as on Windows.
5. **Long chains of links hide nothing.** A system follows at most 40 links in one path on
   Linux, and 32 on macOS. A name that cannot be reached that way is tried under its
   directory's real path.
6. **The walk is a loop.** It keeps the files it has yet to read in a list, so a deep tree
   or a long chain of links does not run out of stack.
7. **The walk is in `knowledge`.** That component already reads rule files, has the same
   walk to fix next, and `policy-pack` already depends on it.

## Testing Plan

1. `file_tree_test.clj`: the order of `file-seq`, loops to the directory itself and to a
   parent, one folder linked twice, a linked file, a broken link, a link as the start, and
   a chain of 45 links. The last test walks 400 directories within each other on a small
   stack, where a walk that calls itself fails.
2. `looping_links_test.clj`: a standards directory and a pack's `rules/`, each with a link
   to itself. Both tests fail on the old walk.
3. 19 mutations of the changed lines, 13 of them before the walk became a loop. 18 were
   caught. The other always uses the real path. It gives the same files unless a path is
   too long for the system.
4. Not run on Windows.

## Deployment Plan

Merge to main. A directory without links gives the same rules as before.

## Known Limits

The knowledge store's rule loader (`knowledge/loader.clj`) has the same walk. That file is
over the layer limit, so the hook refuses edits to it. It needs a split first, which
follows this PR.

## Related Issues/PRs

1. #2982: the issue.
2. #2978: `pr review` refuses standards from a PR that hold a link. That is unchanged.

## Checklist

- [x] Added or updated tests.
- [x] No change for a directory without links.
