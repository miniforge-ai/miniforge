<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a multi-parent merge's checked steps do not run while the repository's config names a program

## Overview

The config listing a multi-parent merge makes before each checked git step now also stops the step when the
repository's own config (local and worktree scopes, included files counted) sets a key that names a program git runs,
or config that can name one. The keys are those of the dag-executor's command-config registry, less an exempt list in
`config/workflow/dag/merge-program-keys.edn`. The merge fails with `:anomalies/dag-multi-parent-merge-failed`,
`:merge/reason :config-programs` and `:merge/program-keys`, each key without the user and password an address in it
can hold. The four steps that read objects, refs or the index (`rev-parse`, `merge-base`, `cat-file`, `ls-files`)
skip only the hook check; `worktree prune` and `worktree remove` skip both, so a refused merge still removes its
worktree.

## Motivation

1. A merge step can run programs the repository's config names: `add` runs a clean filter, the checkouts of
   `worktree add` and `merge` run a smudge filter, `merge` runs a merge driver, and a lazy fetch in a partial clone runs
   the transport and credential programs. An `includeIf` on the linked-worktree path loads config that a listing in the
   host repository shows only as the include key.
2. A rebase already takes these programs only from the global or system config (`:rebase/repository-programs`). The
   merge now follows it, with the same advice: a program for one repository goes through `includeIf` in the global or
   system config.
3. The rule names the keys the merge leaves, each with the reason no merge step runs it, so a key the registry gains
   is refused until someone adds it to the exempt list.

## Changes in Detail

1. `release-executor`:
   1. New `config-listing` namespace: `repository-config-keys`, the bounded listing `config-hooks-failure` made, now
      returning the repository's own keys as `:config/keys`; `hook-key?`, the hook-key test it applied.
   2. `git/config-hooks-failure` is built on them, with unchanged results; it gives the listing
      `config-list-timeout-ms`, or its limit when that is less. Both new functions are on the interface.
2. `dag-executor` interface: `command-config-key-patterns`, the registry's key regexes.
3. `workflow`:
   1. `config/workflow/dag/merge-program-keys.edn`: the exempt registry keys, with a reason each.
   2. `dag-merge-program-keys`: loads that file against its schema when the namespace loads; `refused-key?` is true
      for a key the registry matches and the exempt list does not.
   3. `dag-merge-git/config-refusal` lists once and refuses on hook keys, as before, or else on refused program keys.
      Its refusal holds `:program-keys` beside `:hook-keys`, and its `:err` is the workflow catalog's message. Each
      key it names goes through `pr-lifecycle/config-key-without-userinfo`, the function the rebase's message uses,
      now on the pr-lifecycle interface.
   4. `dag-merge-anomaly/config-refusal-anomaly` gives `:merge/reason :config-programs`, `:merge/program-keys` and the
      new message `:dag.merge/config-programs` for a program refusal. The resolution loop takes the reason and keys
      from it.
   5. `program-free-steps` holds `worktree prune` and `worktree remove`, the only steps with no config check. The
      readers in `hook-free-steps` get the program check and no hook check.
   6. `dag-merge-attempt/prepare-effective-parents` runs the merge step's check once before it reads a parent, so a
      refused config gives the refusal's anomaly rather than that of the read it stopped. A parent branch name that is
      no valid ref still gives branch-name-invalid first, before any git runs. Past the run's deadline the check does
      not start, and the first read gives its deadline failure.
   7. `merge-program-keys.edn` gains `:merge/unexempt-program-keys`: the registry's git-lfs custom-transfer entry,
      which an exempt key does not outweigh, so `alias.` and `pager.` keys holding a custom-transfer path are
      refused. Its schema takes only registry entries there.
   8. `dag-combined-output/land!` fails as a fault, naming the keys, when its first step is refused.
4. The landing of a DAG's combined output runs its first step, `merge-base`, under the program check, so a refused
   config stops it before `one-task/verified-tree?` runs its probes.
5. A text conversion (`diff.<driver>.textconv`) in the repository's own config now stops the landing of a DAG's
   combined output, which ran its diff past the conversion before; the combine's textconv row asserts that.
6. `I-DAG-MULTI-PARENT-MERGE` §3.1 describes the check, and its test table gains a row.

## Refused and left

1. Refused: `hook.*.command` (already refused as a hook key), `include.path`, `includeif.*.path`, filter
   `clean`/`smudge`/`process`, the git-lfs extension and custom-transfer keys, `merge.*.driver`, `diff.external` and
   `diff.*.(command|textconv)`, `gpg.*program` and `gpg.ssh.defaultkeycommand` (a `merge.verifySignatures` in the
   repository's config makes `merge` run them; the merge keeps that setting), and the keys a lazy fetch runs:
   `core.(sshcommand|askpass|gitproxy|alternaterefscommand)`, `credential.*helper` and
   `remote.*.(uploadpack|receivepack|vcs)`.
2. Left, with the reason in the EDN file: `core.hookspath` and `core.fsmonitor` (set on the merge's command line),
   pagers (no terminal), editors (`--no-edit` and `-m`, no rebase), aliases (builtins only), `gc.recentobjectshook`
   (auto gc off), `uploadpack.packobjectshook` (protected config only), `interactive.difffilter`, trailer commands (no
   `--trailer`), and the archive, difftool, mergetool, help, instaweb, gui, imap-send and send-email keys.
3. Unlike the rebase, the listing reads key names only, so an empty `credential.helper` in the repository's config is
   refused too.

## Testing

1. Component tests:
   1. `dag-merge-git-test`: each checked step is refused for program keys, with them; the anomaly for a program
      refusal; each reader step starts under a hook key alone and is refused for program keys or an unlistable
      config; the two cleanup steps start with no listing; a credential key's user and password are left out of the
      refusal.
   2. `dag-merge-program-keys-test`: one sample key per refused and exempt entry; every registry entry matches a sample
      and every exempt entry a registry key; `alias.` and `pager.` custom-transfer keys refused; the file's schema,
      including an unexempt entry outside the registry.
   3. `release-executor.config-hooks-limit-test/test-the-listing-holds-the-repository-s-own-keys`: only local and
      worktree keys.
2. Project tests, real git (`dag-merge-config-programs-integration-test`):
   1. A clean filter defined during resolution: the `add` is refused and the filter does not run.
   2. A merge driver defined after both parents changed one file: no merge, and the driver does not run.
   3. An `includeIf` for linked worktrees defining a smudge filter: no `worktree add`, and the filter does not run.
   4. A local `core.hooksPath` naming a directory of hooks: the merge succeeds and no hook runs.
   5. An `include.path` and a parent branch named `-x`: branch-name-invalid, before the config check.
   6. Best warm runs of three: 610, 465, 496, 597 and 134 ms.
3. `dag-combined-output-integration-test`: its textconv row now defines `diff.upper.textconv` in the repository's
   config after the combine and asserts that the landing fails naming that key and lands nothing, where before the
   landing ran its diff past the text conversion. A new row defines a clean filter after the combine and touches a
   tracked file: the landing fails as a fault naming the filter, the filter does not run, and nothing lands.
4. `dag-merge-deadline-integration-test` runs its git steps in a fresh repository it creates, not in the checkout
   the tests run from, whose own config this check now reads. `dag-orchestrator-test`'s row for parents the
   repository lacks does the same. Its new row: past the deadline, preparing the parents starts no config listing,
   and the result is the read's deadline failure (68 ms).
5. From projects/miniforge with `-M:test:integration`: those namespaces with the merge, combine, resolution, exec and
   orchestrator namespaces, `dag-merge-config-hooks-integration-test`, `push-config-integration-test` and
   `config-hooks-limit-test`: 119 tests, 519 assertions, 0 failures, 0 errors, with git 2.54.0 first on `PATH` and
   again with git 2.48.1.
6. Thirteen mutants, installed in memory. Each is killed, and with each restored the suite of item 5 passes again:
   1. `config-refusal` without the program refusal, the code before this change: killed by items 1.1, 2.1 to 2.3 and
      3.
   2. The exempt list ignored: killed by items 1.1, 1.2 and 2.4.
   3. Every key counted as a registry key: killed by items 1.1, 1.2 and 2.
   4. The exempt file's schema left open: killed by item 1.2.
   5. The scope rule reversed: killed by items 1.3, 2 and 3.
   6. The listing ignoring its limit: killed by `test-a-limit-shortens-the-config-listing` and
      `push-commit-refuses-a-config-that-includes-a-fifo-test`.
   7. `config-hooks-failure` not passing its limit: killed by `test-a-limit-shortens-the-config-listing`.
   8. The anomaly's reason, keys or message for a program refusal dropped (three mutants): killed by items 1.1 and 2.
   9. The resolution loop's reason or program keys dropped (two mutants): killed by item 2.1.
   10. The registry given an entry no sample key matches: killed by item 1.2.
7. Eight mutants for the review's fixes, each killed, and with each restored the merge-git, program-key,
   config-programs, config-hooks and combine namespaces pass again (55 tests, 295 assertions): the readers exempt
   again, the cleanup steps checked, the hook check on the readers, the user and password kept, the unexempt list
   ignored, its schema left open, the check before the first read removed, and the refused landing reported as a
   conflict. The namespaces of item 5 with the merge-git and program-key tests: 85 tests, 408 assertions, 0 failures.
8. The config check placed before the parent-name check, as in the first push of the review's fixes: killed by item
   2.5. Under a stand-in for a CI checkout's config (an `includeIf` and an `http.*.extraheader` key listed for the
   working checkout only), the merge namespaces and `dag-orchestrator-test` pass: 92 tests, 418 assertions. On that
   first push they gave the 16 failures CI showed.
9. The check started past the deadline: killed by item 4's new row.

## Limits

What a refused config now stops besides a merge step:

1. `dag-plan/brick-exists-at`, the plan's probe of which bricks the spec branch has, runs `cat-file` on the host
   repository. A refused config makes it answer absent, so `plan->dag-tasks` adds a dependency on any task the plan
   says creates that brick.
2. A multi-parent task whose parents collapse to one commit fails with the refusal, as one that needs a merge does.
3. A config git cannot list stops the readers too.
4. A checkout made by `actions/checkout` with its default persisted credentials has an `includeIf.gitdir:…path`
   entry in its local config. A multi-parent merge or a combine in that checkout is refused, naming the entry, until
   the checkout uses `persist-credentials: false` or the include moves to the global or system config.

## Follow-up

1. The rebase also refuses an `extensions.partialclone` value starting with `-` and `promisor.acceptfromserverurl`.
   Neither names a program, and neither is in the registry, so this check does not read them.
2. An exemption for an `includeIf` whose target file sets only credential keys would let such a checkout merge. It is
   not built here.

## Size

783 reportable lines in nine commits, a merge of #3678 and a merge of main, measured against main, over the 600-line
budget. The first five commits came to 599. The next two answer the review of this check: the reader steps it now
covers, the user and password left out of its messages, and the git-lfs keys no exemption outweighs. Each closes a way
past the same refusal, so splitting them into another PR would ship this check with those ways open. The last two
keep the parent-name check ahead of the config check, which the reader-step change had moved behind it, and keep the
check from starting past the run's deadline.

MINIFORGE_PR_BUDGET_OVERRIDE: the review's four fixes belong to the program-key check this PR adds; splitting them out
would ship the check with known ways past it.

## Related

1. Stacked on #3678, which added the config check to the merge's git steps.

## Checklist

1. Every new assertion fails under at least one mutant.
2. clj-kondo, cljfmt, stratum lint, and the commit and PR budgets pass.
3. Copilot review comments answered.
