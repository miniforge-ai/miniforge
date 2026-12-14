<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): refuse Cursor in a capsule session

## Overview

Cursor runs with `--force`, and the only limit on its tools is the role's `.cursor/cli.json` allowlist in the
directory it starts in. A capsule (governed) session writes no allowlist: `write-cursor-permissions-for-session!`
does nothing for one, and `cursor-allowlist-refusal` let Cursor run in one. This PR refuses Cursor in every
capsule session, with reason `:capsule-unenforced`. It is one more reason in `cursor-allowlist-refusal`'s cond, so
every agent call that can run Cursor already goes through it, and the error type stays `cursor-allowlist-refused`,
which `readers/allowlist-refused?` reads, so the refusal is terminal as the others are.

## Motivation

A push security review found the gap. Today #2847 refuses a governed Cursor call whose client has a host exec
function. The capsule PRs (2(a), b1) give the governed client capsule exec functions; without this refusal, Cursor
would then run in the capsule with `--force` and no role allowlist. The Cursor binary is not in the task images,
but that is not a control.

## Changes

1. `artifact-session/cursor-allowlist-refusal`: a Cursor client in a capsule session is refused with reason
   `:capsule-unenforced`, before the host checks. Another backend in a capsule session is not refused, as before.
2. That refusal's anomaly is `:unsupported` (no allowlist can be installed there yet); the host reasons keep
   `:conflict`.
3. Catalog message `:artifact-session/cursor-allowlist-capsule-unenforced`, which says to run the role with
   another backend.

## Known Limits

1. The refusal is unconditional. The session-mount PR (b1) lifts it only when it writes the role's `cli.json` into
   the capsule workspace before launch and both of the client's exec functions run in the capsule
   (`completion/capsule-exec?`).
2. Stacked on #2837, which adds the reason cond this extends; it opens against main once #2837 merges.

## Testing Plan

1. `artifact-session-link-test/cursor-is-refused-in-a-capsule-test`: a capsule session made by
   `create-capsule-session!` with a recording exec function refuses a Cursor client with reason
   `:capsule-unenforced`, anomaly `:unsupported` and the catalog message, and makes no capsule call; a Claude
   client in the same session is not refused.
2. The test that said "a capsule writes none" (Cursor not refused in a capsule) is removed; it asserted the gap.
3. One run of `artifact-session-link-test`, `cursor-refusal-terminal-test` and `artifact-session-test`: 55 tests,
   313 assertions, 0 failures, 0 errors.
4. Five source mutants of `artifact_session.clj`, each loaded in place of the file for a run of those tests, and
   each killed: the capsule clause dropped; the capsule clause returning nil; the capsule clause placed before
   the backend check (so Claude is refused too); the anomaly always `:conflict`; the message key missing from
   `cursor-refusal-messages`.

## Deployment Plan

No change for host runs, or for governed runs with Claude, Codex or OpenCode. A governed run with Cursor gets the
refusal instead of running Cursor without its allowlist.

## Related Issues/PRs

1. #2837 (stacked on it): the reason cond and `readers/allowlist-refused?`.
2. #2847: governed calls refuse a host exec function.

## Checklist

1. [x] Refusal returned as data, with its message from the catalog.
2. [x] Host behavior unchanged.
