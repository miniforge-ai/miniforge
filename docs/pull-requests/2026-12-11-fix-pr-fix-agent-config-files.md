<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): restore agent CLI config files byte for byte, never through a link

## Overview

PR 1 of 14 that replace PR #2263. The artifact session's cleanup now puts `.codex/config.toml`, `.cursor/mcp.json`
and `.cursor/cli.json` back byte for byte, keeps `cli.json`'s pre-session bytes in memory, and never writes,
restores or deletes one of those files through a link or a hard link. Based on PR 0
(`refactor/pr-fix-recovery-strata`), which holds only the stratum autofix of `submission_recovery.clj` that change 5
would otherwise carry, so this PR stays under the 600-line budget. It changes the artifact session every workflow
uses and needs nothing from later PRs. PR 2 does the same for the `.miniforge/<role>.edn` files, using
`readers/linked-entry` and `readers/replace-file!` added here.

## Motivation

PR #2263 makes the PR monitor run an implementer session in the PR's own checkout and push what the fix commits.
The artifact session writes miniforge's MCP entry into the agent CLI config files in that checkout and cleans up
after the session. The cleanup re-serialized a tracked config file, which became a change the fix collected; it
kept a `cli.json.mf-bak` backup in the worktree; and it followed links and hard links a session could plant, so it
could write or delete files outside the worktree.

## Changes in Detail

1. Session cleanup restores `.codex/config.toml` and `.cursor/mcp.json` byte for byte. `write-mcp-config!` keeps
   each file's bytes from before it writes (nil when absent) and the bytes it writes; `cleanup-session!` puts the
   original back, or deletes a file the session created, while the file still holds what the session wrote. The
   old cleanup removed the artifact entry and re-serialized the rest (pretty-printed JSON, trimmed TOML), so a
   tracked config became a change the implementer collected and the fix pushed. A config the agent changed in
   the session still gets the entry-removing cleanup, which keeps the agent's change.
2. Session cleanup no longer follows a link at `.codex/config.toml`, `.cursor/mcp.json` or `.cursor/cli.json`. A
   session could replace one with a link to an outside file holding the recorded bytes, so the restore wrote
   through it, or link `.codex/` or `.cursor/`, so the restore, the delete or the entry-removing cleanup reached
   outside. `cleanup-session!` now leaves such a file alone, restore and fallback cleanup both, when any entry on
   its path below the worktree is a link (`artifact-session/linked-config?`, through `readers/linked-entry`).
   `cli-config/restore-config!` writes through a temp file moved over the file (`readers/replace-file!`).
   `write-mcp-config!` does not write a file with a link on its path when the session starts, and a role's
   allowlist rewrite (`write-cursor-permissions-for-session!`) skips a linked `cli.json`. Otherwise a link already
   in the worktree would get the session's entry and keep it, now that cleanup does not follow it. The agent CLI
   then runs without miniforge's entry in that file; Cursor does not run at all (change 5).
3. The pre-session bytes of `.cursor/cli.json` are kept in memory with the other config files
   (`:mcp-config-restore`), not in a `cli.json.mf-bak` file in the worktree. That file was copied and read back
   without the link check, so a session could reach outside the worktree by linking it or `.cursor/`. Cleanup
   (`cli-config/cleanup-cursor-permissions!`) puts the pre-session bytes back through `readers/replace-file!`, or
   deletes the file when there was none, after the same link check as the other files. A role's allowlist rewrite
   changes the file after the session start records what it wrote, so the exact-bytes restore of change 2 does not
   apply to it and this cleanup does, whatever the session left there. If miniforge stops mid-session, the file
   keeps the session's allowlist, as `.codex/config.toml` and `.cursor/mcp.json` already did; the backup file used
   to carry the original over to the next session.
4. Every config file the session writes in the worktree (`.codex/config.toml`, `.cursor/mcp.json`,
   `.cursor/cli.json`), at the start and in the fallback cleanup, now goes to a temp file moved over it
   (`readers/replace-file!`). The link check of change 2 sees symbolic links only; a hard link to an outside file
   was written through by `spit`. The move replaces the entry, so the outside file keeps its bytes.
5. Cursor does not run when the role's allowlist could not be installed. Cursor runs with `--force` and gets no
   `:disallowed-tools`; its allowlist is `.cursor/cli.json`. When change 2 skipped a linked `cli.json`, Cursor read
   the linked file, which can allow what the role forbids, so a read-only reviewer could write.
   `artifact-session/cursor-allowlist-refusal` installs the allowlist and, when the client's backend is Cursor and
   the file has a link on its path, returns a failed LLM response naming the path (`:error :type`
   `"cursor-allowlist-linked"`, a `:conflict` anomaly). The reviewer, implementer, planner and tester sessions and
   the submission retry return it instead of calling the LLM. The reviewer then skips its enumeration retry, which
   would run Cursor outside the session, and reports a reviewer failure with the refusal's message. The submission
   retry now installs the role's allowlist for the planner's retry too; it did so only for the implementer's.
   Other backends, and capsule sessions, which write no Cursor config, are not refused.
6. Session teardown deletes the session directory with `fs/delete-tree`, which does not follow links. With no
   workdir, the config files are in the session directory, and the old `file-seq` walk followed a `.codex` or
   `.cursor` the session replaced with a link to a directory outside, deleting that directory's files.
7. `readers/replace-file!` puts a regular file's POSIX permissions, read without following a link, on the temp
   file before the move. The temp file is created owner-only, so a tracked 0755 config came back 0600, a mode
   change git reports, and a 0640 one lost group read. A file system with no POSIX view is skipped.

## Testing Plan

1. `artifact-session-link-test`: a link at `.codex/config.toml` or at `.codex/`, with the outside file holding what
   the session wrote or another config with the session's entry. The outside file keeps its bytes and the link
   stays. `restore-config!` on a link replaces it and leaves the target as it was. With `.codex/` and `.cursor/`
   linked when the session starts, no outside file is written, by the session or by a role's allowlist rewrite.
2. `artifact-session-link-test`: the change 2 cases repeated for `.cursor/cli.json` and a linked `.cursor/`.
   `cleanup-cursor-permissions!` on a link replaces it and leaves the target as it was. A session over an
   existing `cli.json`, with a role's rewrite, leaves no other file in `.cursor/` and restores the original bytes.
3. `artifact-session-link-test/hard-linked-configs-are-replaced-test`: each config file hard-linked to an outside
   file before the session, and again before cleanup, leaves the outside file as it was.
4. `artifact-session-test`: the `cli.json` cleanup tests give `cleanup-cursor-permissions!` the pre-session bytes,
   where they used to make a `cli.json.mf-bak` backup first.
5. `reviewer-test/test-reviewer-never-runs-cursor-without-its-allowlist`: with a Cursor client and `cli.json`
   linked to a file outside, the reviewer makes no LLM call, retry included, reports an error naming `cli.json`,
   and the outside file keeps its bytes. `artifact-session-link-test/cursor-is-refused-without-its-allowlist-test`:
   with no link the allowlist is written and Cursor may run; with the link, Cursor is refused, and a Claude client
   and a capsule session are not. `every-session-returns-the-refusal-test`: the implementer, planner and tester
   sessions and the submission retry return the refusal and call no LLM.
6. `artifact-session-link-test/default-session-teardown-keeps-a-linked-directory-test`: a session with no workdir
   whose `.codex` became a link to an outside directory; the outside file survives teardown.
   `a-config-file-keeps-its-mode-test`: a 0755 and a 0640 `.codex/config.toml` keep their mode after the session's
   write and after the restore.
7. Every agent test namespace: 656 tests, 3202 assertions, 0 failures.
8. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 24
   mutants, all killed: cleanup through a link (L1); a restore that writes through one (L2); the codex config, the
   cursor MCP config, the cursor allowlist and a role's allowlist rewrite written through a link at the session
   start (L3 to L6); the `cli.json` cleanup without the link check (T5) or writing through a link (T6);
   `cli.json`'s pre-session bytes not kept (T7); a fallback cleanup and a session write through a hard link (T12,
   T13); Cursor never refused, every backend refused, a refusal after the allowlist was installed, a capsule
   refused, and `allowlist-refused?` never matching (A1 to A5); the reviewer, implementer, planner and tester
   sessions and the submission retry running the LLM after a refusal (A6, A8 to A11); the reviewer's enumeration
   retry after a refusal (A7); a teardown that follows links (T1); and a replaced file losing its mode (M1).

## Deployment Plan

No migration. In a worktree where `.codex/config.toml`, `.cursor/mcp.json` or `.cursor/cli.json` is a link, or
sits under a linked directory, an agent session no longer writes miniforge's entry into that file, so that agent
CLI runs without it; a Cursor-backed role fails with a message naming the linked `cli.json` instead of running.
If miniforge stops mid-session, `.cursor/cli.json` keeps the session's allowlist, as the other two files already
did; the backup file used to carry the original over to the next session.

## Security Considerations

A process the session starts can outlive it. The agent CLI runs in a session of its own (`setsid`, through
`agent-processes`), but when it exits normally nothing in miniforge stops what it started. Stopping such processes
is a separate PR, `fix/agent-session-tree-on-exit`. Such a process can swap an agent config file for a link
between the cleanup's link check and its move.

## Known Limits

The link check and the move are not one step (see Security Considerations). The reviewer's enumeration retry,
after a review that does not parse, runs the LLM outside any artifact session, so under Cursor it runs without the
role's allowlist; this PR only keeps it from running after a refusal. A `.cursor/mcp.json.unparseable.bak`
copy the session makes of a non-JSON `mcp.json` stays in the worktree.

## Related Issues/PRs

Part of a stack of 14 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14. This is PR 1.

0. `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone.
1. `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link (this PR).
2. `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session.
3. `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused.
4. `fix/pr-fix-push-by-id`: the checked fix commit is pushed by its id; host-side git refuses ext.
5. `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
6. `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
7. `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the commit and push.
8. `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
9. `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
10. `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
11. `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
12. `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
13. `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on the base branch
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
