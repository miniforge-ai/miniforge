<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): refuse Cursor in a capsule session

## Overview

Cursor runs with `--force`, and the only limit on its tools is the role's `.cursor/cli.json` permissions in the
directory it starts in. A capsule (governed) session writes none: `write-cursor-permissions-for-session!`
does nothing for one, and `cursor-allowlist-refusal` let Cursor run in one. This PR refuses Cursor in every
capsule session, with reason `:capsule-unenforced`. It is one more reason in `cursor-allowlist-refusal`'s cond, which
every role's session call goes through (Known Limit 3 names two agent calls that do not), and the error type stays
`cursor-allowlist-refused`, which `readers/allowlist-refused?` reads, so the refusal is terminal as the others are.

## Motivation

A push security review found the gap. Today #2847 refuses a governed Cursor call whose client has a host exec
function. The capsule PRs (2(a), b1) give the governed client capsule exec functions; without this refusal, Cursor
would then run in the capsule with `--force` and without the role's permissions. The Cursor binary is not in the task images,
but that is not a control.

## Changes

1. `artifact-session/cursor-allowlist-refusal`: a Cursor client in a capsule session is refused with reason
   `:capsule-unenforced`, before the host checks. Another backend in a capsule session is not refused, as before.
2. That refusal's anomaly is `:unsupported` (the role's permissions cannot be installed there yet); the host reasons keep
   `:conflict`.
3. Catalog message `:artifact-session/cursor-allowlist-capsule-unenforced`, which says to run the role with
   another backend.

## Known Limits

1. The refusal is unconditional. The session-mount PR (b1) lifts it only when it installs the role's Cursor
   permissions in the capsule workspace before launch and both of the client's exec functions run in the capsule
   (`completion/capsule-exec?`). What those permissions must hold follows #2951: Cursor's `--force` may approve
   every tool its `cli.json` does not deny, in which case the role's permissions need explicit denies.
2. #2932 (merged) added a `:no-workdir` row to the same cond. The capsule row stays ahead of it and of the other
   host checks, since a capsule session's opts may carry no host workdir.
3. Two agent calls in a governed run do not reach this check, because they build no capsule session: merge
   resolution (`merge-resolution` calls `agent/invoke` with only a worktree path and the run's backend, so
   `with-session` takes the host branch and writes the role's permissions into the host worktree), and the gate's semantic
   judge (`policy-pack/judge` calls `llm/complete` on the run's backend directly). Today #2847 refuses both in a
   governed run, since their client's exec functions are host ones. Once b1 gives the governed client capsule exec
   functions, both would run Cursor in the capsule without the role's permissions. So b1 also refuses a Cursor
   command in the llm capsule exec functions themselves unless the capsule says the role's permissions are
   installed there, which covers calls that never build a session.
4. In a governed run, the callers that run without a session (the reviewer's enumeration retry and response
   repair, the curator's evidence call) still refuse Cursor, but with reason `:missing`, anomaly `:conflict` and
   a message naming a host path, not `:capsule-unenforced`.
5. No role-level test runs a governed session with a Cursor client; the capsule reason is tested at the unit
   level.

## Testing Plan

1. `artifact-session-link-test/cursor-is-refused-in-a-capsule-test`: a capsule session made by
   `create-capsule-session!` refuses a Cursor client with reason `:capsule-unenforced`, anomaly `:unsupported` and
   the catalog message, which is not the key's own name (what a missing key translates to); a Claude client in
   the same session is not refused. With no `:workdir` in the opts the reason is still `:capsule-unenforced`. The
   host refusals (`:missing`, `:linked`, `:elsewhere`, `:no-workdir`) keep anomaly `:conflict`; the catalog falls
   back to the key's name for a missing key, which the message is checked against.
2. The test that said "a capsule writes none" (Cursor not refused in a capsule) is removed; it asserted the gap.
3. One run of `artifact-session-link-test`, `cursor-refusal-terminal-test` and `artifact-session-test`, after the
   merge of #2932: 55 tests, 318 assertions, 0 failures, 0 errors.
4. Twelve mutants, each killed: eleven source mutants of `artifact_session.clj`, each loaded in place of the file for
   a run of those tests (the capsule clause dropped; the capsule clause returning nil; the capsule clause placed
   before the backend check, so Claude is refused too; the capsule clause placed after `:no-workdir`; the
   `:no-workdir` row dropped, which #2932's tests catch; the anomaly always `:conflict`; the anomaly always
   `:unsupported`; the anomaly `:unsupported` for `:linked`, for `:elsewhere` and for `:no-workdir`; the message key
   missing from `cursor-refusal-messages`), and the catalog without the message
   (its key translating to its own name).

## Deployment Plan

No change for host runs, or for governed runs with Claude, Codex or OpenCode. A governed run with Cursor gets the
refusal instead of running Cursor without the role's permissions.

## Related Issues/PRs

1. #2837 (merged): the reason cond and `readers/allowlist-refused?`.
2. #2847: governed calls refuse a host exec function.

## Checklist

1. [x] Refusal returned as data, with its message from the catalog.
2. [x] Host behavior unchanged.
