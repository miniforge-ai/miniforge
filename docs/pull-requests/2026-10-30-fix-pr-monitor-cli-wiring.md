<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Give mf pr monitor a generate-fn and trusted authors

## Overview

`mf pr monitor` now creates its PR monitor with an LLM `generate-fn` and a trusted-author list,
and refuses the two unsafe paths that wiring makes reachable.

## Motivation

The CLI monitor set neither `:generate-fn` nor `:trusted-authors`. Without a `generate-fn` the
handlers skip every change request and question (`:no-generate-fn`) and classify by keyword only.
Without `:trusted-authors` (honoured by the monitor loop since #2193) nobody outside GitHub's
OWNER/MEMBER/COLLABORATOR associations can be trusted.

## Changes in Detail

1. Mechanical: `commands/pr_monitor.clj` used 4 layers (rule 210 budget is 3) only because its
   constants and `sh!` seam lived with their callers; they move unchanged to `pr-monitor-primitives`.
2. New `pr-monitor-agent`: `:generate-fn` from the configured LLM backend and `:trusted-authors`
   from a new `--trusted-authors a,b` flag, used by both the fresh (`--author`) and work-list
   resume paths. The fix arity (fix task, loop context) runs one implementer session per call
   (`fix-generate-fn`), inside the fix loop's own generate, validate and repair loop. It used
   task-executor's generate-fn until main removed that component (#2747); that generate-fn also wrapped
   each call in a second `loop/run-simple` loop (up to 10 iterations) inside the fix loop's own.
3. The text arity (classify a comment, answer a question) calls only completion-only (HTTP)
   backends, with the reviewer role's model from the shared agent model policy
   (`agent/resolve-llm-client-for-role`, now exported from the agent interface): the user's
   execution-tier setting, else `llm.model`, else miniforge's model for the tier on that backend, so
   `anthropic-api` works without `llm.model`. CLI backends can edit files (codex runs with
   `--sandbox=workspace-write` and no approvals, cursor with `--force`, claude honours user
   permission settings), so with one of them the text arity returns nil and `mf pr monitor` prints
   that comments are classified by keyword and questions go unanswered.
4. New `monitor-fix-guard/fix-refusal`, before any budget is spent: a change-request fix runs only
   when the worktree has the PR's head branch checked out at exactly the polled head commit, or at
   the commit this monitor pushed on top of it earlier in the cycle, and has no uncommitted or
   untracked files. The fix loop commits in that worktree and pushes the branch by name: a matching
   name alone would let a fork's PR from its own `main` commit onto, and push to, this repository's
   `main`; any other commit could be unpublished local work the push would publish; and the
   implementer collects every dirty file into its fix. The guard's git probes run in
   `release/local-git-env`, as the fix loop's git commands do, so an inherited `GIT_DIR` cannot
   point them at another repository.
5. Both CLI paths give the monitor `pr-monitor-primitives/operator-logger`: warnings and errors,
   human-readable, on stderr, configured as the CLI's preflight retry logger is. The handlers report
   a skipped change request (a guard refusal, an exhausted budget, a failed fix) only through the
   monitor's `:logger`, and neither path set one, so `mf pr monitor` never showed those refusals.
6. The change-request handler gives the fix loop `:execution/worktree-path` as well as `:worktree-path`.
   The implementer's artifact session (`artifact-session/with-session`) reads only the former; without it
   the session was created with the process's cwd as its workdir, so with `--repo` elsewhere its context
   tools, PreToolUse hook root and pre-session snapshot pointed at a checkout the guard never checked.
7. New `monitor-fix-guard/with-fix-lock`: `route-comment` runs each change request holding an OS file lock
   on `miniforge-pr-monitor-fix.lock` in the worktree's own git dir (`git rev-parse --absolute-git-dir`, so
   each linked worktree has its own), taken with `tryLock` before the guard and held through generation,
   commit and push. Two monitors of one checkout could otherwise both pass the clean-worktree check, and
   one would commit and push the other agent's unfinished edits. When the lock is held elsewhere, or git
   cannot name the git dir, the comment is refused (`:worktree-locked`) before any budget is reserved. The
   OS drops the lock when its process dies. Lock files held in this process are tracked, so a second
   monitor here never opens and closes the file (closing any descriptor drops the process's POSIX lock).
8. A successful change-request fix gets one reply, naming the pushed commit. The fix loop's follow-up replied
   "Fixed in PR #N", N from the PR map's `:pr/id`, and the handler then posted its own "Addressed in commit"
   comment on the PR. The monitor's PR map comes from the poller and has `:pr/number`, not `:pr/id`, so the
   thread reply read "Fixed in PR #" with no number, and one fix got two replies. The fix loop never opens a
   separate PR (every fix is a commit pushed to the PR's own branch), so the controller's reply also named the
   PR it was posted on. Now:
   1. The follow-up (`fix-loop/resolve-comment-thread`) replies in the comment's review thread with "Fixed in
      commit `<sha>`." and resolves the thread as before. `github-conversation/link-fix-pr-to-comment` and its
      message template become `reply-and-resolve`, which posts the message it is given; the interface export is
      renamed with it (nothing outside the component called it).
   2. `run-fix-loop` returns `:reply-posted?`. The handler posts its PR comment only when the follow-up posted
      no reply, and emits `:pr-monitor/reply-posted` only when a reply was posted. The handler gives the fix loop
      a comment id only for a review comment: an issue comment has no review thread, so the fix loop never calls
      the review-comment replies endpoint for one, and its one reply is the PR comment. A review comment gets the
      PR comment only when GitHub refuses the thread reply.
   3. The handler renames the poller's `:pr/number` to `:pr/id` where the map enters the fix loop
      (`monitor-handlers/fix-loop-pr`). The fix loop and the event stream key a PR by `:pr/id`, as the monitor's
      own events already do; without the rename the fix loop's `:pr/fix-pushed` event carried `:pr/id nil`.
9. The fresh (`--author`) path sets the monitor's `:self-author` to the login gh is authenticated as, which
   is the login its replies are posted under, and to the `--author` value only when gh reports none. It was
   always the `--author` value, so watching another login's PRs would read the monitor's own replies as new
   change requests and spend fix budget on them. The work-list path already used the gh login.
10. The implementer's session checkpoint no longer reaches a fix or blocks the next one. After each session the
    implementer writes its Claude session id to `.miniforge/session-id` in its working directory, a path only
    miniforge's own repository ignores. In any other repository git reports it as a changed file: the fix loop
    wrote, committed and pushed it with the fix, and, committed or not, the rewritten file left the worktree dirty,
    so the guard refused every later fix. Now:
    1. The path is one public constant, `implementer.session/session-checkpoint-path`, exported as
       `agent/session-checkpoint-path`.
    2. `implementer.collect/collect-session-artifact` drops that one path from the files it collects, locally and
       in a capsule, and returns nil when no other file is left. Other files under `.miniforge/` are still
       collected. The filter sits in the implementer, not beside `file-artifacts`' own manifest filter, because
       `file_artifacts.clj` spans 6 layers and a commit touching it fails stratum-lint (SL003). The synthetic
       artifact's `:code/summary` ("N files collected ...") is built there and still counts the checkpoint.
    3. The guard's `dirty?` runs `git status` with the pathspec `:(exclude).miniforge/session-id` and
       `--no-literal-pathspecs`, so `GIT_LITERAL_PATHSPECS` cannot turn the exclusion into a path that matches
       nothing and make every worktree look clean.
11. `monitor-fix-guard/fix-refusal` builds the set of allowed head commits with `hash-set`. The `#{sha pushed}`
    literal threw `Duplicate key` when the two were equal: both nil, or a push recorded at the polled head.
12. A fix session's local git calls act on the fix worktree. `fix-generate-fn` runs the implementer inside
    `clojure.java.shell/with-sh-env` set to `release/local-git-env`, so the session's pre-session snapshot and file
    collection (`file-artifacts`, which runs `sh` without `:env`) drop `GIT_DIR`, `GIT_WORK_TREE`,
    `GIT_INDEX_FILE` and git's other repository variables, as the guard's and the commit's git calls do. Before, with
    those inherited, the guard checked the fix worktree while collection read another repository's status. The
    binding is in the CLI because `file_artifacts.clj` spans 6 layers (SL003); the implement phase still runs those
    calls with the inherited environment, as on main.
13. A session reads only the role files it wrote. `create-session!` records the modification time and size of each
    `.miniforge/<role>.edn` already in an explicit worktree (`readers/role-file-stamps`), and `run-session` skips
    a role file that still has them (`readers/stale-roles`). The monitor reuses the PR's worktree, and with
    `.miniforge/` ignored the guard passes, so the previous fix's `implement.edn` (an old `:already-implemented`, or
    old code) was read as the next fix's result, ahead of its collected files. The check covers every host session
    with an explicit worktree, so an implement repair turn that does not rewrite `implement.edn` no longer gets the
    previous turn's. Nine `with-session` tests in `artifact-session-test` and `artifact-session-error-test` wrote
    their role file before the session as a shortcut for an agent writing it; they now write it in the session
    body. `artifact_session_error_test.clj` had no stratum metadata, so a separate mechanical commit first adds what
    `stratum-lint --fix` gives it.
14. Session cleanup restores `.codex/config.toml` and `.cursor/mcp.json` byte for byte. `write-mcp-config!` keeps
    each file's bytes from before it writes (nil when absent) and the bytes it writes; `cleanup-session!` puts the
    original back, or deletes a file the session created, while the file still holds what the session wrote. The
    old cleanup removed the artifact entry and re-serialized the rest (pretty-printed JSON, trimmed TOML), so a
    tracked config became a change the implementer collected and the fix pushed. A config the agent changed in
    the session still gets the entry-removing cleanup, which keeps the agent's change.
15. A fix passes the gate component's `:syntax` and `:no-secrets` gates before it is written
    (`fix-loop/check-fix`). Both read the content of each `:code/files` entry and, given the worktree
    path, the worktree's changes, where the agent wrote its files, measured from the commit HEAD named before the
    session (change 18). The inner loop's built-in gates read only `:artifact/content`, which an implementer's fix
    does not carry, so a file holding a credential reached commit and push unread. A failed gate fails the attempt as
    `:fix-rejected`, logged with each error's
    file and line; nothing is written, committed or pushed. The loop's lint gate only warns, so it is not added.
    The workflow's own callers of the inner loop are unchanged: the workflow runs `gate/outgoing-secrets` before
    it commits or pushes a phase's work.
16. `run-monitor!` gives the monitor the canonical `:worktree-path`. With a relative `--repo`, the guard read the
    path against the process's cwd, but the implementer starts its session in that directory and passes the same
    relative path to the MCP server's `--workdir` and the hook's `--root`, which read it against the session
    directory a second time.
17. Host session cleanup puts the `.miniforge/<role>.edn` files back as they were before the session
    (`readers/restore-role-files!`, from the bytes `readers/role-file-bytes` takes in `create-session!`): a role
    file the session created is deleted, and one it rewrote gets its old bytes back. `run-session` has read them
    by then. In a repo that does not ignore `.miniforge/`, an `implement.edn` submission stayed untracked: the fix
    committed only the files it listed, and the guard then refused every later fix as `:worktree-dirty`.
    Change 13 still keeps a role file that was there before the session from being read as its result.
18. The fix gates read the fix worktree, from the commit the session started on:
    1. `check-fix` gives the gates `:execution/git-env`, the `release/local-git-env` that `run-fix-loop` reads once
       and also uses for the checks in item 19. The gate component's `git-change/run` passes it to `sh` as the whole
       environment of each host git call. Change 12's binding ended with the session, so the gates inherited
       `GIT_DIR` and `GIT_WORK_TREE`: they could read another checkout, where a credential already committed at the
       same path reads as unchanged, while the commit and push used the fix worktree. The guard, the gates and the
       commit now all run git in the one worktree path without the repository variables.
    2. The gates measure from the base change 23 pins (`:execution/task-base-refs`), so a commit made after item
       19's check is still read. The artifact's own `:code/base-refs` are dropped: the implementer
       keeps the keys of a role-file submission, so an agent could name a commit that already holds its credential
       as the base.
19. A fix session must leave HEAD (its commit and the ref it names) and the PR branch where they were
    (`fix-head/state`, read before and after each session). The push sent the PR branch, while the gates read only
    the changes from the commit the session started on. An agent that committed a credential and removed it in a
    second commit left a clean tree; the gates passed it, and the push carried the credential in its history. Now
    a moved HEAD or branch refuses the fix as `:fix-head-moved`, naming the commits the session added, with no
    further attempt on top of them; nothing is committed or pushed, and the commits stay for the operator. When
    git cannot read HEAD, no session starts (`:fix-head-unreadable`). The fix loop refuses rather than scanning
    the session's commits: the implementer returns file changes, from the worktree or its role file, and
    `commit-fix` makes the only commit the loop needs, so nothing in the fix path uses an agent commit.
20. What the push sends is checked at the commit, not only after the session. A process the session left running
    could still commit, rewrite a fix file, or move the branch between item 19's check and the push, and a clean
    filter in the checkout's config could turn the fix's text into other blobs as it was staged; the push then
    carried content the gates never read. `commit-fix` now only commits, and `run-fix-loop` then:
    1. refuses the fix as `:fix-head-moved` unless the commit is one commit whose only parent is the base
       (`fix-head/unpushable-commits`: `git rev-list --parents <base>..<commit>`), naming the commits found;
    2. runs the fix gates again on the commit's own files (`fix-head/commit-files`, the blobs as committed, so after
       any clean filter) and refuses as `:fix-commit-rejected` when one fails;
    3. pushes that commit by its id (`release/push-commit!`, `git push origin <commit>^{commit}:refs/heads/<branch>`,
       change 51), a plain fast-forward that a remote branch which moved rejects. Whatever a local ref names by then
       is not sent.

    Both refusals end the loop: a later attempt would build on the unpushed commit and push it. The commit stays for
    the operator. The gates read the commit, not the staged index, because a commit cannot change between the gates
    and the push, while the index lock file can change before the commit. `fix-head` reads objects with
    `--no-replace-objects`, as the gates already did: a replace ref could otherwise show the fix commit's parent as
    the recorded head while the push sends the real history.
21. Every git command the gates run disables hooks (`git-change/git-argv` adds `-c core.hooksPath=/dev/null`). The
    secret gate's `git add -A` snapshot ran the checkout's `post-index-change` hook, in the monitor's environment,
    before the fix was judged.
22. Session cleanup no longer follows a link when it puts a role file back. A session could replace
    `implement.edn`, or `.miniforge/`, with a link, so the restore wrote the saved bytes, or deleted a file, outside
    the worktree. `readers/restore-role-files!` now leaves a role file alone when any entry on its path below the
    worktree is a link (`readers/linked-entry`, read without following links) and returns those links; it writes
    through a temp file in the same directory moved over the role file (`readers/replace-file!`), which replaces a
    link rather than writing through it.
23. Every attempt measures from one base, pinned when the fix loop starts: the PR branch's tip on origin
    (`fix-head/remote-tip`, `git ls-remote` through `release/remote-branch-sha!`). Each attempt read HEAD afresh, so
    when a commit step failed after it committed, the next attempt took that commit as its base: its content was
    never gated and the next push sent it. Now HEAD and the PR branch must be at the base before every attempt,
    the first included, or the loop stops as `:fix-head-moved`, naming the commits they hold beyond it; nothing is
    reset. The gates, the range check and the commit-file check all measure from the base. When origin cannot be
    asked, or has no such branch, no session starts (`:fix-head-unreadable`). After a failed push, a next attempt
    stops the same way, since HEAD holds the unpushed commit.
24. A session must leave the git configuration as it was (`fix-config/snapshot`, read before the first session, after
    each session, and just before the push). A session that set `core.sshCommand`, a credential helper or a filter
    driver had git run it, with the monitor's credentials, when the fix loop staged, gated or pushed. The snapshot
    holds every entry `git config --list --includes` reads, `info/attributes` and the git dir's location. It reads
    the user's and the system's config as well as the repository's: the session keeps `HOME`, so its
    `git config --global` reaches the file the push reads. A difference refuses the fix as
    `:fix-git-config-changed`, naming the changed keys with any subsection shown as `*` and no values, since a
    credential helper line or a URL can hold a secret. After the session nothing is committed; before the push the
    commit stays unpushed. The config stays as the session left it, for the operator. The push already ran with
    `-c core.hooksPath=/dev/null` (`push-fix`), so no pre-push hook runs; `commit-fix-runs-git-with-hooks-disabled-test`
    covers it.
25. A worktree's git configuration is approved once, outside the worktree and its git dir, and a fix starts only
    while the configuration is unchanged. Change 24 compared within one loop only, against a snapshot read when that
    loop started. A refused session left its config in place, and the next loop took that config as its baseline;
    its first git command, `ls-remote` for the base, already ran a `core.sshCommand` the session set. Now
    `fix-trust` keeps an approved snapshot and a quarantine record per worktree in the monitor's state directory
    (`<miniforge home>/state/pr-monitor/worktrees/<SHA-256 of the canonical path>/`). A snapshot holds SHA-256
    digests of the config entries and attributes files, never values. It is recorded when a new PR monitor is
    created on the worktree and none exists (`create-monitor` through `fix-trust/adopt!`, change 31); a restart
    compares against it. The fix loop, before `ls-remote`, and the monitor's fix guard, before `git status`, refuse a quarantined
    worktree (`:fix-quarantined`) and a config that is not the approved one (`:fix-git-config-changed`, which also
    quarantines it). A `:fix-git-config-changed` or `:fix-head-moved` refusal from the fix loop quarantines the
    worktree too. It stays refused until the operator runs `mf pr monitor --approve-config --repo <path>`, which
    approves the current config, clears the quarantine, and prints the key names it approved, subsections as `*`.
26. The config is compared again just before staging and just before the commit (`config-guard`, passed to
    `commit-fix`); a change stops the fix there, and a staged index is discarded. Every git command of the fix loop,
    its gates and the monitor's fix guard passes `-c core.fsmonitor=false` next to `-c core.hooksPath=/dev/null`, so
    an fsmonitor hook the approved config names never runs. The snapshot leaves those two options out (scope
    `command` in `git config --show-scope`); `release/local-git-env` removes `GIT_CONFIG_PARAMETERS` and
    `GIT_CONFIG_COUNT`, so nothing else has that scope.
27. The snapshot also holds the user's attributes file: the file `core.attributesFile` names, else
    `$XDG_CONFIG_HOME/git/attributes`, else `~/.config/git/attributes`. Like `info/attributes`, it can assign a filter
    driver to any path and is not in the worktree the gates read.
28. A quarantined worktree is refused before any git command. Change 25 read the configuration first, so the request
    after a refusal still ran `git config` and `git rev-parse` there, and the monitor's fix lock ran
    `git rev-parse --absolute-git-dir` before the guard. `fix-trust/record-refusal` reads only the stored records,
    the quarantine and (change 31) the approved one, and the monitor checks it before it takes the fix lock.
    `admission-refusal!` takes the configuration snapshot as a delay and forces it only when the worktree is not
    quarantined; the fix loop and the guard call it that way.
29. The configuration is compared after each session, before the implementer's own git commands read the worktree.
    The implementer collects the fix with `git status` and `git diff` (`file-artifacts`), which run the fsmonitor
    hook and the filters the configuration names, and it did so before the fix loop compared the configuration. The
    fix loop now passes its compare to generate-fn in the context as `:execution/session-check-fn`. The implementer
    calls it right after each session (`impl-collect/session-stop`); when it returns a change, the implementer
    collects nothing, starts no recovery session, and fails the turn with the check's result. After generate-fn
    returns, the fix loop compares the configuration before it reads HEAD. The CLI's fix generate-fn also runs the
    implementer's git with `core.fsmonitor=false` and `core.hooksPath=/dev/null`, set as `GIT_CONFIG_COUNT`,
    `GIT_CONFIG_KEY_n` and `GIT_CONFIG_VALUE_n` (`pr-lifecycle/hooks-disabled-git-env`), so an fsmonitor hook the
    approved configuration names does not run there either. The agent CLI's environment is built apart from this one
    and does not get them.
30. Session cleanup no longer follows a link at `.codex/config.toml`, `.cursor/mcp.json` or `.cursor/cli.json`. A
    session could replace one with a link to an outside file holding the recorded bytes, so the restore wrote
    through it, or link `.codex/` or `.cursor/`, so the restore, the delete or the entry-removing cleanup reached
    outside. `cleanup-session!` now leaves such a file alone, restore and fallback cleanup both, when any entry on
    its path below the worktree is a link (`artifact-session/linked-config?`, through `readers/linked-entry`).
    `cli-config/restore-config!` writes through a temp file moved over the file (`readers/replace-file!`).
    `write-mcp-config!` does not write a file with a link on its path when the session starts, and a role's
    allowlist rewrite (`write-cursor-permissions-for-session!`) skips a linked `cli.json`. Otherwise a link already
    in the worktree would get the session's entry and keep it, now that cleanup does not follow it. The agent CLI
    then runs without miniforge's entry in that file.
31. Nothing in the fix path approves a configuration. Change 25 recorded one at the first fix in a worktree that had
    none, so such a checkout took whatever config it had then, possibly one an earlier session wrote. Now the fix
    loop and the monitor's fix guard refuse a worktree with no approved record as `:fix-config-unverified`, before
    any git command and without writing a record. The message names `mf pr monitor --approve-config --repo <path>`
    and the checkout. `fix-trust/record-refusal` checks the quarantine and the approved record, both file reads,
    before the monitor's fix lock; `admission-refusal!` checks them before it forces the snapshot. Two writers
    remain. `create-monitor` approves through `fix-trust/adopt!` only for a new monitor: one whose repo has nothing
    in the monitor's state directory (`monitor-state/new-monitor?`, `monitor-store/repo-dir`). The other is the
    operator's approve command. A restart, with watermarks or budgets saved for the repo, approves nothing, since a
    restart is when a checkout a session changed would otherwise be trusted. A repo slug that cannot be resolved
    approves nothing either.
32. The pre-session bytes of `.cursor/cli.json` are kept in memory with the other config files
    (`:mcp-config-restore`), not in a `cli.json.mf-bak` file in the worktree. That file was copied and read back
    without the link check, so a session could reach outside the worktree by linking it or `.cursor/`. Cleanup
    (`cli-config/cleanup-cursor-permissions!`) puts the pre-session bytes back through `readers/replace-file!`, or
    deletes the file when there was none, after the same link check as the other files. A role's allowlist rewrite
    changes the file after the session start records what it wrote, so the exact-bytes restore of change 30 does not
    apply to it and this cleanup does, whatever the session left there. If miniforge stops mid-session, the file
    keeps the session's allowlist, as `.codex/config.toml` and `.cursor/mcp.json` already did; the backup file used
    to carry the original over to the next session.
33. An approved helper can run a file a session can rewrite. The snapshot holds digests of config values, so
    `filter.x.clean=sh scripts/filter.sh` still matches after the session rewrites `scripts/filter.sh`, and the fix
    loop's `git add` would run the new script with the monitor's environment. The snapshot now also names the entries
    the fix loop may not run with (`fix-config/worktree-helpers`, rules in `fix-helpers`):
    1. Program keys (`fix-helpers/program-key?`): filter `clean`, `smudge` and `process`; `core.sshCommand`,
       `core.askPass`, `core.fsmonitor`, `core.gitProxy`, `core.editor`, `core.pager`, `sequence.editor`,
       `pager.*` and `interactive.diffFilter`; `gpg.program`, `gpg.*.program` and `gpg.ssh.defaultKeyCommand`;
       credential helpers, URL-scoped ones included; `diff.external`, diff `textconv` and `command`; merge drivers;
       a remote's `receivepack` and `uploadpack`, and `uploadpack.packObjectsHook`, which a push or fetch over a
       local path runs here; `alias.*`, checked only as a `!` command. A git boolean in `core.fsmonitor` or
       `pager.*` is not a command.
    2. A program-key value holding shell syntax is refused outright: `$`, a backtick, `;`, `|`, `&`, `(`, `)`, `<`,
       `>`, a newline, quotes, a backslash, glob characters and braces. Git's leading `!` is removed first.
    3. The first word must resolve to a file whose real path is outside the worktree and its git dirs: `~` expanded;
       an absolute path resolved with `toRealPath`; a path with a `/` from the worktree, where git runs helpers; a
       bare name from git's exec path, then PATH. A credential helper that is neither a `!` command nor an absolute
       path resolves only as `git-credential-<name>`, never as the bare name, since git runs `git credential-<name>`.
       A name resolves to the first regular file this process may execute, which the shell runs, and only when that
       is also the first file with its owner execute bit, which git's own lookup runs (`fix-helpers/owner-executable?`).
       A file both skip, such as one without execute permission, therefore does not hide a later link into the
       worktree, and a name the two lookups would resolve to different files is refused. They differ only for a file
       another user owns or when the monitor runs as root. A name is refused when it resolves nowhere. `~user` is not
       resolved, so it is refused.
    4. Every other word, as written, without a `-x` or `--opt=` prefix, and after an `=`, with `~` expanded and a
       relative path taken from the worktree, is refused when it names an existing file whose real path is in the
       worktree or a git dir. That covers `node x.js` and `-i./key` without naming interpreters. A file the session
       creates later changes the named set, which the after-session comparison refuses.
    5. A remote URL or push URL on the `ext::` transport, or an insteadOf rule whose base is one, is refused. So is
       any alias named `credential-*`: git runs it when it finds no `git-credential-<name>` program.
    6. While PATH has an empty or relative entry, which git and its helpers resolve in the worktree they run in, or
       an entry in the worktree or a git dir, the snapshot names `PATH` and every configuration is refused: git's
       default `ssh` and `gpg`, and a remote helper for a `<transport>::` URL, are found on PATH too. An exec path in
       the worktree or a git dir, or a relative one, which git resolves in the worktree as well, is named
       `GIT_EXEC_PATH` and refused the same way, since git runs its own programs from it.
    7. Git runs helpers in the worktree, so an interpreter can load worktree code without naming an existing path:
       `python -m mod`, `node x` finding `x.js`, `perl -Ilib`. Every word of the command is checked, by its name
       as written and as resolved, against the interpreters and launchers in `config/pr-lifecycle/fix-helpers.edn`
       (shells, python, node, deno, bun, perl, ruby, php, lua, Rscript, pwsh, tclsh, awk, sed, make, expect,
       osascript, and env, nice, nohup, timeout and xargs). From the first word that matches, the command is
       refused when a later word is a code or module option (one dash with `c`, `e`, `m`, `r`, `I`, `M`, `p`, `s`
       or `i` among its letters, or `--eval`, `--require`, `--import`, `--loader`, `--experimental-loader`,
       `--print`, `--rcfile`, `--init-file`, `--interactive`) or a lone `-`, when no later word names a script, or
       when a later word that is not an option is not an absolute path resolving outside the worktree and its git
       dirs, or is under `/dev` or `/proc`. Git gives a filter the file on stdin, so each of these runs the file:
       no script, `sh -s` (commands from stdin), `-i` (an interactive interpreter reads stdin after the script),
       `-` and `/dev/stdin`. Because every word is checked, a launcher not on the list, as in
       `stdbuf -o0 python3 -m mod`, does not get around the rule. That refuses `sh %f`, which git fills in with the
       worktree file.
    8. The environment variables that name a command git runs (`GIT_SSH_COMMAND`, `GIT_SSH`, `GIT_ASKPASS`,
       `SSH_ASKPASS`, `GIT_PROXY_COMMAND`, `GIT_EXTERNAL_DIFF`, `GIT_EDITOR`, `GIT_SEQUENCE_EDITOR`, `GIT_PAGER`)
       are checked as the config key they stand for; the monitor's git children inherit them. A refused one is named
       by the variable.

    Real paths are compared, so neither a link nor a change of case hides a worktree file. `fix-trust/approve!`
    refuses such a configuration and records nothing; `admission-refusal!` refuses the fix as
    `:fix-helper-in-worktree`. Both messages name the key, with subsections as `*`, never the value. `mf pr monitor
    --approve-config` prints each program key with its value, so the operator sees what they approve; the values stay
    in memory and are not recorded. The snapshot holds the key names only, so a quarantine also fires when the set
    changes after approval.
34. Every config file the session writes in the worktree (`.codex/config.toml`, `.cursor/mcp.json`,
    `.cursor/cli.json`), at the start and in the fallback cleanup, now goes to a temp file moved over it
    (`readers/replace-file!`). The link check of change 30 sees symbolic links only; a hard link to an outside file
    was written through by `spit`. The move replaces the entry, so the outside file keeps its bytes.
35. Every host-side git call of the fix path, the gates and the task worktree's persist calls passes
    `-c protocol.ext.allow=never` next to `core.hooksPath=/dev/null` and `core.fsmonitor=false`
    (`git-dir/hooks-disabled-args`, `git-change/git-argv`, `worktree/hook-free-git-args`), so an `ext::` remote
    never runs its command, whatever the configuration allows. The fix path's `ls-remote` and push reach the
    remote; the gate and persist calls do not today, and carry the option so a later one cannot.
36. The config fingerprint digests the key and its values joined by NUL (`=` before a value, `-` for none) instead
    of their printed form. Under a caller's `*print-length*` of 1, `["core.sshcommand" ["a"]]` and
    `["core.sshcommand" ["b"]]` printed the same, so a changed helper matched the approved fingerprint.
37. The fix's push passes `--no-follow-tags` (`release/push-commit!`). With `push.followTags` set, it also sent
    annotated tags reachable from the commit, which a session could create on the base commit with any annotation
    and which no gate reads. It also passes `--recurse-submodules=no`: with `push.recurseSubmodules=only`, git
    pushes submodules only, leaves the branch unpushed and still succeeds, so the monitor would reply to a fix
    that never reached the PR.
38. A role file counts as an earlier session's leftover (`readers/stale-roles`) only when both its size and time and
    its bytes are unchanged. A rewrite that kept the size and the time was taken as stale, so the session's result
    was skipped and cleanup put the old bytes back.
39. Git runs some programs by name when neither the config nor the environment names one: `ssh` for an ssh remote,
    `ssh-keygen`, `gpg` or `gpgsm` to sign, `git-remote-http` and `git-remote-https` for an https remote, and
    `git-receive-pack` and `git-upload-pack` over a local path. Change 33 refused them only when PATH or the exec
    path itself was in the worktree or a git dir. A PATH directory outside could still hold `ssh` as a link into
    the checkout, and a session can rewrite its target. The snapshot now resolves each of these programs, listed as
    `:fix-helpers/implicit-programs` in `config/pr-lifecycle/fix-helpers.edn`, as git does: exec path, then PATH
    (`fix-helpers/program-path`). It names the program in `worktree-helpers` when it resolves into the worktree or
    a git dir (`fix-helpers/implicit-inside?`), so approval and admission refuse it. Git looks the name up on the
    same exec path and PATH, and the compare before the push includes where each resolves and its bytes (change
    40). The file git runs is therefore the one checked, unless it changes after that compare.
40. An approved helper outside the worktree can still be rewritten by a session that can write it: by its path, or
    through a hard link the session creates in the worktree and then removes. The helper's resolved path and the
    config stay the same, so the snapshot matched, and staging or the push would run the new bytes with the
    monitor's credentials. The snapshot now holds `:helper-files`: one digest of the real path and the SHA-256 of
    the bytes of every file the helpers run or name. `fix-helpers/named-files` gives these files: the program as
    resolved, and each other word naming an existing file, read as in change 33 item 4. They are collected for the
    config's program keys, the environment's helper commands (change 33 item 8) and the programs of change 39. A
    rewrite, or another file first on PATH, changes the digest. The compares after the session, before staging,
    before the commit and before the push then refuse the fix as `:fix-git-config-changed` naming `helper-files`,
    and at admission the worktree is also quarantined. `fix-config/file-digest` now streams a file's bytes into the
    digest, instead of decoding the whole file to a string, since a program can be megabytes.
41. The programs of change 39 read configuration of their own that can name a command. `ssh` reads `~/.ssh/config`
    and `/etc/ssh/ssh_config`, and every file their `Include` lines name; a `ProxyCommand` or `Match exec` there
    runs a command. `gpg`, `gpgsm` and `gpg-agent` read the `.conf` files in `~/.gnupg` (or `GNUPGHOME`), where an
    option such as `pinentry-program` names a program. A session could add one, and the monitor's next push or
    signed commit would run it. `:helper-files` now also digests these files (`fix-helpers/config-files`):
    1. ssh's two files, listed with the directory a relative `Include` is taken from (`~/.ssh`, `/etc/ssh`) as
       `:fix-helpers/ssh-configs`, and each file an `Include` names (`fix-helpers/ssh-includes`), `~` expanded and
       wildcards matched in any path component (`fix-helpers/glob-paths`), nested up to 16 levels, ssh's own limit.
    2. Every `.conf` file in `GNUPGHOME`, or `~/.gnupg` when it is not set.
    A changed, added or removed file changes the digest and refuses the fix, as for change 40. `ssh -F /dev/null`
    was not used: it would drop the user's host aliases and keys.
42. `fix-helpers/implicit-inside?` failed open: a program of change 39 that `program-path` resolves to no file
    counted as not inside, even with an entry of that name on the exec path or PATH, such as a file neither the
    shell nor git runs, a link to nothing, or a pair of files the two lookups pick differently. It now counts as
    inside when it resolves to no file and such an entry exists (`fix-helpers/path-candidates`, links not followed),
    so approval and admission refuse it. An unsafe PATH is excluded, since it already refuses every name and is
    named itself.
43. The config also selects programs git runs by name: `remote.<name>.vcs` makes git run `git-remote-<vcs>`, and so
    does a remote URL or push URL of the form `<transport>::<address>`, or `<scheme>://` with a scheme git does
    not handle itself (`:fix-helpers/native-schemes`: ssh, git, file and their aliases).
    `fix-helpers/remote-helpers` lists them, and they are checked and digested as the programs of change 39 are:
    named in `worktree-helpers` when they resolve into the worktree or a git dir, or to no file while an entry of
    that name exists, and their files are part of `helper-files`.
44. `fix-config/file-digest` opened whatever was at a path. A session could replace `.git/info/attributes` with a
    FIFO, whose open blocks with no writer, or link it to `/dev/zero`, which never ends, and the next snapshot would
    hang while holding the worktree's fix lock. It now returns `:unreadable`, without opening the file, for anything
    that is not a regular file once links are followed, and for a file larger than `:fix-helpers/max-digest-bytes`
    (256 MiB); a read that passes the bound also stops there. An `:unreadable` attributes file makes the snapshot
    unreadable (`fix-trust/readable?`), so admission refuses as `:fix-config-unreadable`, and after a session the
    compare names `info/attributes`. A helper file that becomes unreadable changes `helper-files`.
45. Change 43 lower-cased a URL's scheme before comparing it with the native schemes, trimmed a remote's vcs, read
    an insteadOf rule's base on its own, and took a scheme only when it started with a letter. Git does none of
    these. It compares schemes case-sensitively, so `SSH://` runs `git-remote-SSH`; it takes the vcs as written;
    it rewrites a URL with the rule's base, which can join a prefix and the rest of the URL into a `<transport>::`
    name; and a scheme may start with a digit. `fix-helpers/url-helper` now takes the name as written, and
    `remote-helpers` reads each remote URL as written and as every insteadOf or pushInsteadOf rule whose prefix it
    starts with rewrites it (`rewritten-urls`). Git uses only the longest such prefix, so the set holds the URL git
    uses. Checked against git 2.54: `SSH://`, `Ssh://` and `1x://` URLs each ran a helper from PATH.
46. `file-digest`'s `:unreadable` for a helper file larger than `:fix-helpers/max-digest-bytes` went into the
    `helper-files` digest as text, so the digest stayed the same when a session rewrote the file and kept it that
    large. `helper-files` is now `:unreadable` when any of its files is, and `fix-trust/readable?` checks it, so
    approval refuses as unreadable and admission as `:fix-config-unreadable`.
47. The ssh `Include` walk read each configuration file whole (`slurp`), so a session could make `~/.ssh/config`
    or a file it includes large enough to fill the monitor's heap, or a FIFO, while the fix lock is held.
    `fix-helpers/text-of` now reads only a regular file, and at most `:fix-helpers/max-config-bytes` (1 MiB) of
    it; a larger one yields no Includes. The ssh and gpg configuration files are digested to the same bound, so
    such a file makes `helper-files` `:unreadable` and the fix is refused.
48. `remote.<name>.vcs=ext` selects git's ext transport, which runs the URL as a command once
    `protocol.ext.allow` is `always`, a value the repository config can set; so does an insteadOf rule that
    joins its base and a URL into `ext::`. `fix-helpers/ext-transport?` saw neither. The fix loop's own git runs
    with `protocol.ext.allow=never`, but `fix-head/remote-tip` asks origin through
    `release/remote-branch-sha!`, which runs `git ls-remote` without it. `:fix-helpers/refused-remote-helpers`
    (`git-remote-ext`, in any case) now names such a remote helper in `worktree-helpers`, so approval and
    admission refuse it before `remote-tip` runs.
49. The config fingerprint keeps the order of each key's values, not the order of different keys. Git reads that
    order too: of two insteadOf rules whose prefixes match a URL to the same length, the first listed wins, so a
    session could move one rule after the other and change where the push goes without changing the
    fingerprint. The snapshot now also holds `:config-order`, the digest of the keys in the order
    `git config --list` gives them (`fix-config/key-order`). `changed` names `config-order` when only that order
    differs.
50. An ssh command can select its configuration file with `-F`, as in `core.sshCommand=ssh -F <file>`. That file was
    digested, as a file the command names, but its `Include` lines were not followed, so a session could change an
    included file and the monitor's push would run a new `ProxyCommand` from it. `fix-helpers/config-files` now
    also starts the Include walk from each file an ssh command selects with `-F`, in the config keys of
    `:fix-helpers/ssh-command-keys` or in the environment variables that stand for them (`GIT_SSH_COMMAND`), with
    a relative Include taken from `~/.ssh` as ssh takes it. `ssh-config-options` reads the options as ssh's getopt
    does (`:fix-helpers/ssh-arg-options`), so `-F x`, `-Fx`, `-vF x` and `-vFx` all select x, and `-o -F` does not.
51. `release/push-commit!` pushed `<sha>:refs/heads/<branch>`. Git matches a push source against local ref names
    before it reads it as an object id, so a process the session left running could create a branch named exactly
    the commit's id, pointing at a commit the gates did not read, and the push would send that. The refspec is now
    `<sha>^{commit}:refs/heads/<branch>`, which matches no ref name. Checked against git 2.54: with such a branch,
    the plain refspec pushed the branch's commit and the peeled one pushed the named commit.

## Testing Plan

1. `pr-monitor-test`: both monitor-starting paths receive a `generate-fn`, the parsed trusted
   set and the operator logger (fails on main); the LLM client and config are stubbed, so no test
   reads host state. `operator-logger-prints-warnings-on-stderr-test`: a refusal warning is printed
   on stderr; an info entry is not, and nothing goes to stdout.
2. `pr-monitor-agent-test`: flag parsing, text arity on an HTTP backend, nil on failure, agent
   backends never called, fix arity delegates to the implementer; with `anthropic-api` and no
   `llm.model` the prompt's client carries the policy's model.
3. `monitor-fix-guard-test`: refusals for no generate-fn, another branch, the same branch name at
   another commit; the handler refuses before spending budget and logs the refusal as a warning on
   the monitor's logger. On a real temporary git repository:
   an untracked file or a modified tracked file is refused, an unpushed local commit on the PR's
   head is refused and the same commit recorded as this monitor's push is not, and the probes use
   the environment `release/local-git-env` gives. A second change request in one cycle builds on
   the first fix; a commit the monitor did not push is refused.
4. `pr-monitor-agent-test/fix-session-runs-in-the-monitor-worktree-test`: a change request run through the
   real fix loop, the CLI generate-fn and the implementer creates its session with the monitor's worktree
   as `:workdir` (fails without change 6: the session gets no workdir).
5. `monitor-fix-guard-test/fix-lock-test`: on a real repository, while the test holds the fix lock a change
   request is refused with no budget reserved and no fix loop started; once released, the next one runs
   (fails without change 7, and fails if the lock is not released). Checked by hand: a lock held by a
   separate `bb` process refuses, under the JVM and under babashka.
6. After merging main: every pr-lifecycle test namespace, `pr-monitor-test`,
   `pr-monitor-agent-test`, `main-test` and the agent model tests pass.
7. `monitor-fix-reply-test`: a change request routed through the real monitor (fix lock and guard, budget files,
   fix loop and its follow-up), with git committing and pushing to a local origin; only the generate-fn and gh
   are faked. gh is asked to write exactly one thread reply, "Fixed in commit `<sha>`.", and to resolve that
   thread; nothing is posted on the PR, and the `:pr/fix-pushed` event carries `:pr/id 7`. Both assertions fail
   without change 8 (the thread got "Fixed in PR #", the PR a second reply, the event `:pr/id nil`). When
   GitHub refuses the thread reply, the PR gets the one reply. An issue comment gets exactly one PR comment and
   no replies call (fails without the review-comment check in item 2). `fix-loop-test` checks that the
   follow-up gets the commit sha; `github-conversation-test` follows the rename.
8. `pr-monitor-test/fresh-author-path-skips-worklist-test`: with `--author alice` and gh authenticated as
   another login, the monitor's `:self-author` is the gh login. It fails with `:self-author` set from
   `--author`.
9. `implementer.collect-test`: in a temporary repository that does not ignore `.miniforge/`, a session that
   writes its checkpoint and one file collects only that file, locally and through a capsule executor; a session
   that writes only its checkpoint collects nothing. `monitor-fix-guard-test/session-checkpoint-is-not-dirt-test`:
   the untracked checkpoint alone, or a committed one the next session rewrote, leaves the worktree clean; another
   untracked file makes it dirty, also under `GIT_LITERAL_PATHSPECS`. Each test fails with its half of change 10
   reverted.
10. `monitor-fix-guard-test/fix-refusal-test`: a push recorded at the polled head is not refused, and a PR map with
    no `:pr/sha` and no recorded push is refused as `:worktree-not-on-pr-branch`. Both throw with the literal.
11. `pr-monitor-agent-test` runs fixes through the monitor's generate-fn and the real implementer in temporary
    repositories, with only the agent's session replaced by one that writes given files:
    1. `fix-session-ignores-inherited-repository-env-test`: with `GIT_DIR`, `GIT_WORK_TREE` and `GIT_INDEX_FILE`
       of another repository bound as the environment `sh` inherits, the fix collects the file it wrote.
    2. `role-file-already-in-the-worktree-is-not-the-fix-test`: a worktree that ignores `.miniforge/` already
       holds an `implement.edn` with `:already-implemented`. The fix's artifact is the file it wrote, and the
       leftover keeps its bytes; a fix that rewrites it is read as its result, and the leftover is put back.
    3. `tracked-agent-configs-keep-their-bytes-test`: with a tracked compact `.cursor/mcp.json` and a tracked
       `.codex/config.toml` with no final newline, a no-op fix collects nothing, both files keep their bytes and
       `git status` is clean.

    Each fails with its change (12, 13 or 14) reverted.
12. Fixes run through the real fix loop with the monitor's generate-fn and the real implementer; only the agent's
    session and the push are replaced:
    1. `fix-holding-a-credential-is-not-committed-test`: a fix file holding an AWS access key id leaves HEAD
       where it was and pushes nothing. Without change 15 the key is committed and pushed.
    2. `role-file-submissions-leave-the-worktree-clean-test`: without an ignore rule, two consecutive fixes
       submitted through `.miniforge/implement.edn` each commit only their own file, and the guard finds the
       worktree clean after each. Without change 17 the first leaves `implement.edn` behind.

    `pr-monitor-test/relative-repo-reaches-the-monitor-canonical-test`: a `--repo` relative to the cwd reaches the
    monitor as the canonical directory; without change 16 it stays relative.
13. `fix-loop-head-test` runs `run-fix-loop` in temporary repositories with the session and the push stubbed. The
    credential is an obviously fake `FAKE_TEST_TOKEN` assignment that the secret gate's `_TOKEN` pattern flags.
    1. `uncommitted-fix-is-committed-and-pushed-test`: a session that only writes a file gets one commit, on the
       recorded head, and a push.
    2. `gates-read-the-fix-worktree-under-inherited-git-env-test`: with `GIT_DIR` and `GIT_WORK_TREE` of a
       repository that already commits the credential at the same path, a fix adding it is not committed or pushed.
    3. `session-commits-are-refused-test`: a session that commits the credential, removes it in a second commit and
       leaves a harmless fix is refused as `:fix-head-moved`, naming both commits, and nothing is pushed. A session
       commit with no credential is refused too.
    4. `session-moving-the-pr-branch-is-refused-test`: a session that points the PR branch at a commit holding the
       credential and puts HEAD back is refused, and nothing is pushed. `session-switching-head-is-refused-test`: a
       session that checks out another branch at the same commit is refused, so no fix lands on a ref the push does
       not send.
    5. `artifact-base-refs-do-not-move-the-gate-base-test`: an artifact naming a commit that holds the credential
       as its base is not committed or pushed.
    6. `gates-measure-from-the-recorded-head-test`: with the session check stubbed to see no change, commits that
       add and remove the credential are still read by the gates, and nothing is pushed.
    7. `unreadable-head-starts-no-session-test`: outside a git repository no session runs.

    Each of 2 to 7 fails with its guard removed, one mutant at a time: the env not passed to `sh`, only the branch
    compared, the branch or HEAD's ref not recorded, the artifact's base refs kept, the gates measured from HEAD,
    the session run without a readable HEAD.
14. Change 20 is tested in `fix-loop-head-test` with a real bare origin; a step of the fix loop is wrapped to change
    the worktree right after it.
    1. `one-checked-commit-is-pushed-test`: the origin's branch is one commit on the recorded head.
    2. `commits-after-the-session-are-not-pushed-test`: commits that add and remove the credential after the
       session: refused as `:fix-head-moved`, naming them, and the origin is unchanged.
    3. `a-merge-commit-is-not-pushed-test`: a `MERGE_HEAD` (no-ff) naming a commit already in the history makes the
       fix commit a merge: refused, and the origin is unchanged.
    4. `files-changed-after-the-gates-are-not-pushed-test`: a fix file rewritten with the credential after the
       gates read it: refused as `:fix-commit-rejected`. `a-clean-filter-credential-is-not-pushed-test`: a clean
       filter turns the fix's harmless text into the credential: refused, origin unchanged.
    5. `push-sends-the-checked-commit-not-the-branch-test`: the local branch moved to a credential commit just
       before the push: the origin gets the checked commit.
    6. `a-replace-ref-does-not-hide-commits-test`: commits before the fix commit, hidden by `git replace --graft`:
       refused, origin unchanged.

    `release-executor.git-env-test/push-commit-sends-the-named-commit-test` covers `push-commit!`: the named commit
    is sent, not the local branch; a ref name or a short id is refused; a non-fast-forward is rejected. Change 21:
    `no-secrets-test/a-hook-the-checkout-names-does-not-run-test`. Change 22: `artifact-session-restore-test`, with
    a linked role file, a linked `.miniforge/`, and `replace-file!` over a link; the outside file is never touched.
    Each guard fails a test with it removed, one mutant at a time: the range check, the parent check, the push by
    branch name, the second gate run (both the rewrite and the filter test), `--no-replace-objects` in `fix-head`,
    the gate's hook setting, the restore's link check, and the restore's write through a link.
15. Changes 23 and 24, with a real bare origin:
    1. `fix-loop-head-test/a-commit-a-failed-attempt-left-is-not-built-on-test`: the commit step fails after it
       commits. With two attempts allowed, the second does not run, the loop stops as `:fix-head-moved` naming the
       commit, and the origin is unchanged.
    2. `fix-loop-config-test`: a session that adds `core.sshCommand`, that writes it to the user's config
       (`GIT_CONFIG_GLOBAL` stands in for `~/.gitconfig`), that adds an include of a worktree file and writes the key
       there, that edits a worktree file an earlier include names, that adds a filter driver, or that only assigns an
       existing driver in `info/attributes`: each is refused before the commit, the origin is unchanged, and no filter
       runs. A key set after the session stops the push. A session that changes no config is pushed.

    Each guard fails a test with it removed, one mutant at a time: the base read from the attempt's HEAD, the check
    before an attempt, the config compare after the session (three tests) and before the push, the config read
    without includes or from the repository only, `info/attributes` left out, a subsection shown in a key name, and
    the push's hook setting.
16. Changes 25 to 27, with a real bare origin and a temporary `MINIFORGE_HOME` (the `with-temp-home` fixture):
    1. `fix-loop-trust-test`: a refused session sets `core.sshCommand` to a command that creates a marker file and
       points origin at an ssh URL. The next loop is refused as quarantined and, with the quarantine record deleted,
       as not approved. The marker never exists: `ls-remote` never ran the command.
    2. A session that commits quarantines the worktree; with the checkout reset it is still refused, and after
       `fix-trust/approve!` the fix is pushed.
    3. The config set while `check-fix` runs: nothing is staged. Set while the fix is staged: nothing is committed
       and no index lock is left.
    4. A session that edits the file `core.attributesFile` names, or the XDG default: refused.
    5. A `core.fsmonitor` hook in the approved config: the fix is pushed and the hook never runs; a plain
       `git status` in the same checkout runs it.
    6. A monitor created on the worktree approves its config; a change after it, across a second `create-monitor`,
       is refused before `ls-remote`.
    7. `monitor-fix-guard-test`: a quarantined checkout is refused before `git status`. `pr-monitor-test`:
       `--approve-config` prints the key names, subsections as `*`, and starts no monitor. `fix-loop-config-test`:
       each refusal of change 24 now also shows that no gate ran.

    Each guard fails a test with it removed, one mutant at a time: the quarantine check, the approved compare,
    `ls-remote` before admission, a refusal that does not quarantine, the compare before staging and before the
    commit, either attributes file left out, the fix guard's admission, the fsmonitor setting in the fix loop's and
    the gate's git commands, the `command` scope kept, an approval that keeps the quarantine, a monitor that does not
    approve, and a restart that approves again. With the earlier ones, 42 mutants, all killed.
17. Changes 28 to 30:
    1. `monitor-fix-reply-test`: one monitor gets two change requests. The first fix session points origin at an
       ssh URL and sets `core.sshCommand` to a command that creates a marker: refused as `:fix-git-config-changed`.
       The second is refused as `:fix-quarantined` with no git command started, counted at
       `babashka.process/process*` and `clojure.java.shell/sh` (`fix-loop-fixtures/git-commands`), and the marker
       never exists. `fix-loop-trust-test` and `monitor-fix-guard-test` show the same for the fix loop and the guard.
    2. `pr-monitor-agent-test`, through the CLI's generate-fn and the real implementer: a session that sets
       `core.fsmonitor` is refused, and no git command runs through `clojure.java.shell` after it. With
       `core.fsmonitor` in the approved configuration the fix is pushed and the hook never runs.
       `implementer-session-check-test`: a stopped turn collects nothing, starts no recovery session, and fails with
       the check's result. `fix-loop-trust-test`: after a session changes the configuration, the loop is refused
       without reading HEAD again.
    3. `artifact-session-link-test`: a link at `.codex/config.toml` or at `.codex/`, with the outside file holding what
       the session wrote or another config with the session's entry. The outside file keeps its bytes and the link
       stays. `restore-config!` on a link replaces it and leaves the target as it was. With `.codex/` and `.cursor/`
       linked when the session starts, no outside file is written, by the session or by a role's allowlist rewrite.

    The new guards, one mutant at a time: the quarantine check before the fix lock, the config read before the
    quarantine in `admission-refusal!`, the fix loop and the guard, collection after a stopping check, a stopped turn
    that is not an error or gets a recovery session, no check passed to the implementer, HEAD read before the
    compare, the implementer's git without the hook settings, cleanup through a link, a restore that writes through
    one, and each config file written through one at the start. 18 new mutants; with the earlier ones, 60, all killed.
18. Changes 31 and 32:
    1. `fix-loop-trust-test`: a fix in a checkout with no approved record is refused as `:fix-config-unverified`.
       No git command starts, no session runs, no record is written, and the message names the approve command and
       the checkout. A monitor created with no saved state for its repo approves the checkout; a change after it,
       across a restart, is refused before `ls-remote`. A monitor restarted with a saved watermark and no record
       approves nothing, and its fix is refused with no git command.
    2. `monitor-fix-guard-test`: the check before the fix lock and the guard both refuse an unapproved checkout with
       no git command and write no record. `monitor-fix-reply-test`: a change request to a restarted monitor with no
       approved record is refused with no git command and no reply.
    3. `artifact-session-link-test`: the change 30 cases repeated for `.cursor/cli.json` and a linked `.cursor/`.
       `cleanup-cursor-permissions!` on a link replaces it and leaves the target as it was. A session over an
       existing `cli.json`, with a role's rewrite, leaves no other file in `.cursor/` and restores the original bytes.
    4. The fixtures that run real fix loops approve their checkouts (`fix-loop-fixtures/checkout!`), and a test that
       changes the configuration before its first fix approves it again with `fix-trust/approve!`.

    5. Changes 33 and 34: `fix-loop-trust-test`: with `filter.x.clean=sh scripts/filter.sh` assigned to the fix's
       file, `approve!` returns an anomaly naming `filter.*.clean` and not the script, and writes no record; with the
       config adopted, the fix is refused as `:fix-helper-in-worktree` and the script never runs.
       `filter.lfs.process=git-lfs filter-process`, with `git-lfs` on PATH outside the checkout, is approved,
       returned with its value, and the fix is pushed. `pr-monitor-test`: `--approve-config` prints the program key
       with its value.
       `artifact-session-link-test`: each config file hard-linked to an outside file before the session, and again
       before cleanup, leaves the outside file as it was. `main-test`: the `pr monitor` dispatch spec includes
       `--approve-config`.

    The new guards, one mutant at a time: `record-if-absent!` back in `admission-refusal!`, the check before the fix
    lock reading only the quarantine, a restart that approves (`new-monitor?` always true), the `cli.json` cleanup
    without the link check, the helper check dropped at admission and at approval, and a session write and a
    fallback cleanup written through a hard link. 12 new mutants; with the earlier ones, 72, all killed.
19. Changes 33 (revised) and 35 to 38:
    1. `fix-helpers-test/each-bypass-is-refused-test`, on a temp layout standing in for PATH, the exec path and HOME:
       `$PWD/scripts/x`, `git-lfs filter-process $PWD/x`, a backtick form, `git-lfs ~/repo/scripts/x`, `node x.js`, a
       case-changed path, a link from outside to a worktree script, `scripts/x`, a script in a git dir outside the
       worktree, `~other/x`, `ssh -i./scripts/key`, `ssh -oIdentityFile=scripts/key`, an unresolved credential
       helper, a `!` credential helper running a worktree script, the added keys, and both `ext::` forms.
    2. `programs-outside-the-checkout-are-accepted-test`: `git-lfs filter-process`, `git-lfs clean -- %f`,
       `osxkeychain` (as `git-credential-osxkeychain` on the exec path), `!<abs>/gh auth git-credential` (a temp
       stand-in for `/usr/local/bin/gh`), an empty credential helper, `ssh -i ~/.ssh/id_ed25519`, a sibling
       directory with the worktree's name as prefix, git booleans in `core.fsmonitor` and `pager.log`, and keys
       that run nothing.
    3. Also refused, for the second security review and the round's findings: a credential helper found only as a
       bare program, `alias.credential-x` as `!sh ./x` and as `status`, a `!` alias running a worktree script,
       `python3 -m mod`, `node x`, `perl -Ilib x.pl`, `sh -c '. ./x'`, `sh -ec <abs>`, `node --require=<abs> <abs>`,
       `py -m mod` through a link to python3, `env python3 -m mod`, `sh %f`, a bare `sh` filter, a bare `python3`
       textconv, `stdbuf -o0 python3 -m mod`, `stdbuf py -m mod`, `xargs -I% %`, `sh -s /dev/null`,
       `sh -s <abs>`, `python3 -i <abs>`, `python3 - <abs>`, `node --interactive <abs>` and `sh /dev/stdin`; accepted:
       `<abs>/python3 <abs>/helper.py`, standing in for `/usr/bin/python3 /opt/tools/helper.py`, the same behind
       `<abs>/stdbuf -o0`, `alias.co=checkout` and a `!` alias running a program outside.
       `fix-loop-trust-test/a-helper-running-a-checkout-file-is-refused-test`: `filter.run.clean` set to `sh %f`
       or to `sh -s /dev/null` is refused at approval and at admission, and the file never runs. `fix-loop-config-test/a-helper-in-the-environment-is-checked-test`:
       `GIT_SSH_COMMAND` naming a worktree file and `GIT_EXEC_PATH` in the worktree, as an absolute path and as the
       relative `tools`, are named; an ssh command outside is not.
    4. `an-unsafe-path-refuses-bare-names-test`: an empty, a relative and a worktree PATH entry each refuse a bare
       name; an absolute program is still accepted. `fix-loop-config-test`: with an empty PATH entry the snapshot
       names `PATH` (`a-path-entry-in-the-worktree-refuses-the-configuration-test`), and `credential.helper=store`,
       found only on git's exec path, is accepted (`a-credential-helper-on-the-exec-path-is-accepted-test`).
    5. `fix-loop-config-test/an-ext-remote-never-runs-test`: with `protocol.ext.allow=always` in the checkout and an
       `ext::` origin, the fix loop's `ls-remote` fails and the command never runs. `git-change-test` and
       `worktree-persist-commit-test` check that the gate's and the persist commit's git calls carry the option.
    6. `fix-loop-trust-test/a-changed-helper-is-refused-under-truncated-printing-test`: with `*print-length*` 1 at
       approval and at admission, a changed `core.sshCommand` is refused as `:fix-git-config-changed`, naming
       `core.sshcommand`.
    7. `git-env-test/push-commit-sends-the-named-commit-test`: with `push.followTags` and an annotated tag on the
       pushed history, the remote gets the commit and no tag; with `push.recurseSubmodules=only`, the remote still
       gets the commit.
    8. `artifact-session-restore-test/a-role-file-rewritten-in-place-is-not-stale-test`: an untouched role file is
       stale; one rewritten with the same size and time, or with the same bytes and a new time, is not.
    9. `fix-helpers-test/a-file-the-path-lookup-skips-hides-nothing-test`: with a file without execute permission
       first on PATH and a link into the worktree after it, a filter naming it is refused; a name found only
       without execute permission resolves to nothing; a later executable program outside resolves; and when git's
       lookup would pick a different file from the shell's (its owner-bit check stubbed), the name resolves to
       nothing. `git-checks-the-owner-execute-bit-test`: a file is owner-executable only with that bit. The temp
       layout's files are now executable, as programs on PATH must be.

    One mutant per rule and per fix: 28 new; with the earlier ones, 126, all killed.
20. Changes 39 and 40:
    1. `fix-helpers-test/named-files-test`: a filter's program and script, a credential helper's
       `git-credential-<name>` on the exec path, an identity file joined to `-i` and after `-oIdentityFile=`, and a
       `!` alias's program; nothing for a non-`!` alias, a git boolean or a blank credential helper.
       `an-implicit-program-linked-into-the-checkout-is-inside-test`: `ssh` linked from a PATH directory outside the
       checkout to a checkout file resolves inside; the plain one does not.
    2. `fix-loop-trust-test/ssh-linked-into-the-checkout-is-refused-test`: with no ssh command configured and `ssh`
       in a PATH directory outside the checkout linked to a checkout file, approval refuses naming `ssh` and records
       nothing, admission refuses as `:fix-helper-in-worktree` with keys `["ssh"]`, and the file never runs.
    3. `fix-loop-config-test/ssh-linked-into-the-checkout-in-a-session-is-refused-test`: a session that creates that
       link is refused before any gate, naming `worktree-helpers` and `helper-files`.
    4. `fix-loop-config-test/a-helper-file-rewritten-in-a-session-is-refused-test`: a helper file outside the
       worktree, named as a filter's script, as a filter's program, by `GIT_SSH_COMMAND`, or found as `ssh` on PATH,
       is rewritten by the session through a hard link it creates in the worktree and then removes. Each case is
       refused before any gate, naming only `helper-files`, and the rewritten filter never runs.

    One mutant per check, 10 new, all killed: an implicit program never counts as inside; `worktree-helpers`
    skips the implicit programs; `changed` ignores `helper-files`; the snapshot holds none; `named-files` drops the
    program, the arguments, or the credential lookup; `helper-files` drops the environment's helpers or the
    implicit programs; and `file-digest` ignores the content. With the earlier ones, 136, all killed. One earlier
    mutant, the config fingerprint digesting printed text, survived once `helper-files` existed: its test (item 6
    of 19) changes `core.sshCommand` from one file to another, which now changes `helper-files` too. That test
    now also checks that `core.sshcommand` itself is named, and the mutant is killed again.
21. Changes 41 and 42, and the compare before the push:
    1. `fix-helpers-test/config-files-test`: ssh's config and the files its `Include` lines name, through a glob, a
       quoted name with a space, a `~` path, an upper-case keyword, `=` and a nested include, with a comment and a
       missing file left out, and a self-include followed once; gpg's `.conf` files and not its other files;
       `:ssh-include-depth` 1 stops at the first level; `GNUPGHOME` is read when set.
    2. `fix-helpers-test/an-implicit-program-that-resolves-to-no-file-fails-closed-test`: `ssh` with only a file
       without execute permission, or a link to nothing, on PATH counts as inside; a name with no entry does not;
       an unsafe PATH does not, since PATH is named itself.
    3. `fix-loop-config-test/ssh-or-gpg-config-changed-in-a-session-is-refused-test`, with HOME a temp directory:
       a session that adds a `ProxyCommand` to `~/.ssh/config`, changes a file included through another included
       file, or adds `~/.gnupg/gpg.conf` is refused before any gate, naming only `helper-files`.
    4. `fix-loop-config-test/a-helper-file-rewritten-after-the-commit-stops-the-push-test`: `ssh` on PATH
       rewritten after the commit leaves the commit unpushed, naming `helper-files`.

    9 new mutants, all killed: `helper-files` leaves out the config files; `Include` lines are not followed; they
    are followed one level only; the depth is ignored; gpg's files are left out; `GNUPGHOME` is ignored; an
    unresolved implicit program is never inside; a link to nothing is no candidate; and no compare before the
    push, run against the new push test.
22. Changes 43, 44 and 45:
    1. `fix-helpers-test/url-helper-test`: a `custom::` URL and `s3://`, `https://` and `1x://` URLs name their
       helper; `SSH://`, `Ssh://` and `HTTPS://` name `git-remote-SSH`, `git-remote-Ssh` and `git-remote-HTTPS`;
       ssh, git+ssh and file URLs, scp-like and local paths, and no URL name none. `rewritten-urls-test`: every
       prefix a URL starts with gives its base and the rest. `remote-helpers-test`: a vcs with a leading space, as
       written; an `SSH://` URL; and URLs that name a helper only once an insteadOf or a pushInsteadOf rule
       rewrites them; sorted and once each, while a `custom::` value of another key names none.
    2. `fix-loop-trust-test/ssh-linked-into-the-checkout-is-refused-test` also runs with `git-remote-custom`,
       selected by `remote.other.vcs`, and `git-remote-SSH`, selected by an `SSH://` `remote.other.url`, linked
       into the checkout: each is refused at approval and admission, naming it.
       `a-helper-file-rewritten-in-a-session-is-refused-test` adds `git-remote-custom` on PATH as a fifth case.
    3. `fix-loop-config-test/an-attributes-file-that-is-not-a-regular-file-is-refused-test`: a session that
       replaces `info/attributes` with a FIFO is refused naming it, within the test's 60-second bound; a link to
       `/dev/zero` before the fix is refused at admission as `:fix-config-unreadable`.
       `file-digest-reads-only-bounded-regular-files-test`: a file at the bound is digested, one byte over is
       `:unreadable`, `/dev/zero` is `:unreadable`, and a missing file is nil.

    11 new mutants, all killed: `worktree-helpers` or `helper-files` skips the remote helpers; a URL transport
    selects none; every scheme selects one; a scheme is compared lower-cased; insteadOf rewrites are ignored; a
    scheme must start with a letter; a vcs is trimmed; `file-digest` opens a file that is not regular; it reads
    past the bound; and an unreadable attributes file counts as readable. The FIFO test
    writes to the FIFO when its 60-second bound passes, so a snapshot blocked opening it returns and the loop's
    test redefinitions end; without that, the mutant that opens the FIFO left them in place for every later test.
23. Changes 46 to 49:
    1. `fix-loop-trust-test/a-helper-too-large-to-digest-is-refused-test`: with `:fix-helpers/max-digest-bytes`
       below the size of ssh, approval refuses and records nothing; approved at the normal bound, admission then
       refuses as `:fix-config-unreadable`.
    2. `fix-helpers-test/text-of-test`: a file within the limit is read; one byte over, `/dev/zero`, a missing
       file and a FIFO are not, and the FIFO read does not block.
       `fix-loop-config-test/an-ssh-config-too-large-to-read-is-refused-test`: `~/.ssh/config`, with HOME a temp
       directory, grows past `:fix-helpers/max-config-bytes` after approval: admission refuses as
       `:fix-config-unreadable`.
    3. `fix-loop-trust-test/ext-selected-by-a-vcs-or-a-rewrite-is-refused-test`: with `protocol.ext.allow=always`
       and origin's URL a script, `remote.origin.vcs=ext`, or an insteadOf rule joining `ex` and `zzt::<script>`,
       is refused at approval and at admission naming `git-remote-ext`, and the script never runs.
    4. `fix-loop-config-test/reordered-config-keys-are-refused-test`: a session that moves one of two insteadOf
       rules for the same prefix after the other is refused before any gate, naming only `config-order`.

    8 new mutants, all killed: `helper-files` digests an unreadable file as text; `readable?` ignores the helper
    files; `text-of` opens a file that is not regular; it reads past its limit; the configuration files are
    digested to the helper bound; no remote helper is refused; the snapshot holds no key order; and `changed`
    never names it. With the earlier ones, 164, all killed.
24. `fix-loop-trust-test/a-helper-outside-the-checkout-is-accepted-test` now runs git with an empty global config
    and no system config. CI runners set `filter.lfs.process` in their global config, so approval listed the value
    twice and the test failed in CI.
25. Changes 50 and 51:
    1. `fix-helpers-test/ssh-config-options-test`: `-F x`, `-Fx`, `-vF x`, `-vFx` and `-v -F x` select x; `-o -F x`,
       `-iF`, `-- -F x` and a trailing `-F` select nothing. `config-files-test`: a file `core.sshcommand` selects
       with `-F`, what it includes relative to `~/.ssh`, and a file `GIT_SSH_COMMAND` selects with `-F<file>` are
       listed; none of them without those commands.
    2. `fix-loop-config-test/a-file-an-ssh-F-config-includes-changed-in-a-session-is-refused-test`:
       `core.sshCommand` is `ssh -F` with a file outside `~/.ssh` that includes another; a session that adds a
       `ProxyCommand` to the included file is refused before any gate, naming only `helper-files`.
    3. `release-executor.git-env-test/push-commit-sends-the-named-commit-test`: with a branch named exactly the
       fix commit's id, pointing at a later commit, the remote gets the fix commit.

    5 new mutants, all killed: `config-files` skips the files `-F` selects; an option's argument is always the next
    word; `GIT_SSH_COMMAND` is skipped; an argument-taking option before `F` is not seen; and the push refspec
    without `^{commit}`. With the earlier ones, 169, all killed.

## Deployment Plan

No migration. Operators who want LLM classification and answers configure an HTTP backend.
`anthropic-api` needs no `llm.model`; `openai-api`, `gemini-api`, `openrouter` and `openai-compat`
still do, because the model policy has no default for them. Change-request fixes need the monitor to
run in a clean checkout of the PR's head. Only one monitor fixes in a checkout at a time; while it does, another
monitor's change requests for that checkout are refused and not retried. After a fix refused as `:fix-head-moved`
or `:fix-commit-rejected`, the checkout stays as it was left, unpushed commits included, and the guard refuses later
fixes until the operator restores it. After `:fix-git-config-changed`, the configuration stays as the session left
it. The fix loop asks origin for the PR branch's tip when it starts, so origin must be reachable then.
A checkout's git configuration is approved when a PR monitor is created on it and the monitor's state directory
holds nothing for its repo. Two cases need one `mf pr monitor --approve-config --repo <path>` before any fix runs:
a monitor that existed before this change, restarted on its checkout, and a new checkout of a repo a monitor has
state for. Until then every fix there is refused as `:fix-config-unverified`, with a message naming the command and
the checkout. So is a fix loop in a worktree no monitor was created on, such as the workflow controller's. After a
refusal as
`:fix-git-config-changed` or `:fix-head-moved`, or a config change, fixes in that checkout stop until the operator
inspects it and runs `mf pr monitor --approve-config --repo <path>`. A checkout whose git configuration runs a
program from the checkout or its git directory (change 33) cannot be approved and gets no automated fixes until
that helper points outside it. A push to the PR between the monitor's poll and
the fix loop's start also stops the loop as `:fix-head-moved`, and so quarantines the checkout. In a worktree where
`.codex/config.toml`, `.cursor/mcp.json` or `.cursor/cli.json` is a link, or sits under a linked directory, an agent
session no longer writes miniforge's entry into that file, so that agent CLI runs without it.

## Security Considerations

The approved configuration is only as trustworthy as the moment it is recorded. `mf pr monitor` adopts a checkout
the operator set up, so the first monitor created on it, with no state saved for its repo, records the operator's
config. A workflow worktree is different: the observe phase creates its monitor after the implement phase's agents
have run in it, so when nothing is saved for the repo, a config change made during implement would be approved.
Follow-up: record the snapshot in the dag-executor right after it creates the worktree, through a function in a
lower shared component, so dag-executor does not depend on pr-lifecycle.

A `.gitattributes` the session writes in the worktree stays allowed. It can only assign drivers the approved config
defines, and the second gate run reads the committed blobs, after any clean filter ran (change 20).

`release/remote-branch-sha!` (`git remote get-url`, `git ls-remote`) takes no extra git options. Neither command reads
the index or runs a hook. `ls-remote` can run what the config names, such as `core.sshCommand`, which is why the fix
loop calls it only after admission.

A process the session starts can outlive it. The agent CLI runs in a session of its own (`setsid`, through
`agent-processes`), but when it exits normally nothing in miniforge stops what it started. Its process tree is
killed only when the call fails (timeout, stream anomaly, network drop, cancellation, interrupt, an exception, or a
CLI that does not exit after closing its output) and at miniforge's exit, and then only the processes still listed as
its descendants. A command the agent's Bash tool starts in the background and detaches keeps running. Such a
process can rewrite files, move refs, or change the git config after the checks above. The commit check, the second
gate run and the config compares keep its changes out of what is pushed. The compares after the session, before
staging and before the commit narrow what still runs: a filter it sets between a compare and the next git command
runs there, such as the implementer's `git status` after the session check or `git add` after the compare before
staging, and a `gpg.program` it sets between the compare before the commit and the commit runs at the commit. It
can also swap a role file or an agent config file for a link between the cleanup's check and its move.
Such a process can also rewrite a helper file (change 40) or a configuration file (change 41) between the compare
before the push and the push, and the push then runs the new bytes. Stopping such processes is a separate PR,
`fix/agent-session-tree-on-exit`.

The compares of the whole snapshot, `:helper-files` included, sit right before the git commands that run a
helper with what the monitor holds: `git add` (clean filters) after the compare before staging, `git commit`
(signing) after the compare before the commit, and the push after the compare before the push. The implementer's
`git status` and `git diff` and the gates' git reads run after the compare that follows the session. The one
command that reaches the remote before a session, `ls-remote`, runs once per loop, after the admission compare;
the fix path runs no fetch. A mismatch at any compare refuses the fix.

## Known Limits

The helper check of change 33 reads files, not programs, so it narrows the risk and does not close it. A helper binary
outside the worktree that reads the worktree itself is not seen: a script under `$HOME` that changes into the
checkout and runs a file there, or a program not on the interpreter list that reads its working directory or runs
an argument's contents as code. The interpreter list and the code options in `config/pr-lifecycle/fix-helpers.edn`
cover the common interpreters and launchers, not every program that can run code. For the rest the operator's
approval is the trust boundary: approval prints every program key with its value, and the operator should not
approve one that runs a file in the checkout. A repo whose helpers run scripts from the checkout cannot use automated
fixes; that is intended.

The check refuses rather than parse shell, so some working helpers are refused: any value with quotes, a backslash,
a glob or a variable, an absolute path with spaces, a bare name the monitor's PATH does not find, an interpreter
helper with a relative script or an option value, and a credential helper installed only as a bare program. Every
configuration is refused while PATH has an empty, relative or worktree entry. Such a helper or PATH has to be changed
before the checkout can be approved.

The digests of change 40 cover the files a helper runs or names, not what those load: a script's imports, a
library, or the contents of a directory it names. They also cover the files git runs for the fix loop's commands,
not git itself or this process: the snapshot runs git, so it cannot check git first. A session that can write the git
binary, or another file the
monitor itself runs, is not caught by it. The remedy is a session that cannot write them.

An update of a file change 39, 40 or 41 digests, such as a package manager upgrading ssh, gpg or git's transport
programs, or the operator editing `~/.ssh/config` or `~/.gnupg/gpg.conf`, changes `helper-files`. The next fix is
then refused, and the worktree quarantined, until the operator approves the configuration again with
`mf pr monitor --approve-config`.

An ssh `Include` path that uses a `%` token or an environment variable is not expanded, so the files it names are
not digested.

A helper file larger than `:fix-helpers/max-digest-bytes` (256 MiB), or an ssh or gpg configuration file larger
than `:fix-helpers/max-config-bytes` (1 MiB), makes the configuration unreadable: approval and every fix are refused
until the file is smaller or the bound in `config/pr-lifecycle/fix-helpers.edn` is raised. The refusal does not
name the file.

`file-digest` checks a file's type before it opens it. A process the session left running that swaps a regular
file for a FIFO between the check and the open still blocks that snapshot, and with it the worktree's fix lock,
until something writes to the FIFO or the monitor stops.

A compare and the git command after it are not one step. A process the session left running can still rewrite a
digested file after the compare reads it and before git runs it; the compares make that window short, not empty.
Follow-up: once `fix/agent-session-tree-on-exit` merges, take the snapshot after the session only once the
session's process group is stopped, so no process of the session is left to write.

In the default local mode the session runs with the user's own rights. Its agent can write any file the user can,
so these checks narrow what the monitor itself will run with its credentials; they do not contain the session.
Governed mode, which runs each task in a container, is the containment boundary.

`--approve-config` reads the configuration twice, once for the recorded snapshot and once for the printed values.
A process that rewrites the configuration between the two reads could show values other than the ones recorded; a
later change is still caught by the snapshot at admission.

## Related Issues/PRs

- #2267 (merged): task-executor passes the task and worktree to the implementer. #2747 (merged) removed
  task-executor.
- #2259 (merged): fills the fix task's `:description`. The fix prompt on main reads the monitor's
  `{:body :path :line}` review comments (`fix-prompt/review-change`).
- Follow-ups: cross-repository detection from `isCrossRepository` in the poller; retrying refused
  comments (the loop advances its watermark before routing; `monitor_loop.clj` needs a split first);
  a tool-disabled completion API in the llm component; the implement phase's local git calls in
  `file-artifacts` still inherit the repository variables (`file_artifacts.clj` needs a split first); a
  `.cursor/mcp.json.unparseable.bak` copy the session makes of a non-JSON `mcp.json` stays in the worktree;
  capsule sessions do not yet restore their role files; the inner loop's built-in gates still read only
  `:artifact/content`; strip push credentials from the session's environment: changes 19 and 20 cover what the
  fix loop pushes, not a push the agent's own tools make during the session; stop what a session leaves running
  (`fix/agent-session-tree-on-exit`, see Security Considerations); record a workflow worktree's approved git
  configuration in the dag-executor when it creates the worktree (see Security Considerations).

## Checklist

- [x] New assertions fail on main
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
