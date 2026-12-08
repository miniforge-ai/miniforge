<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(gate): split the stale-references gate into namespaces of at most three strata

## Overview

`components/gate/src/ai/miniforge/gate/stale_references.clj` (6 strata) is
split into three namespaces of at most three strata each. The code is moved,
not rewritten, and behavior is unchanged. The docstrings the move touches are
cut to the current contract; the rationale they carried is recorded below.

| Namespace | Holds | Strata |
|---|---|---|
| `stale-references` | the token analysis: patterns, `code-text`, `content-tokens`, `token-present?`, `token-referenced?`, `removed-tokens`, `producer-families` and the path helpers. It no longer runs git or registers anything. | 3 |
| `stale-references.repo` | the git queries the gate runs in the worktree: `git`, `change-base`, `before-content`, `worktree-changed-paths`, `referencing-files`, `first-hit` | 2 |
| `stale-references.check` | `removed-per-file`, `check-stale-references` and the gate's registration | 3 |

## Motivation

The pre-commit stratum gate (rule 210, SL003) fails any commit that touches a
file over the three-stratum budget. `stale_references.clj` had six, so no fix
to the gate could be committed.

The fix waiting on this is dogfood findings 83 and 70b, agreed with the
operator: the gate should count a token as removed only when the file
produced it (a map key or value, an `assoc` key, a def'd name, a key
destructured in a `defn`'s arguments), not when the file stopped reading it.
In run 45, two tasks failed after repeated stale-references denials: task 30
for a removed read of another component's `:data` key (83), and task 10 for
keywords of another component's shared anomaly vocabulary that the file
stopped using (70b). That change edits the token analysis, so it is the
follow-up PR.

## Changes in Detail

1. The namespaces above, under `components/gate/src/ai/miniforge/gate/`.
   The `stale-references` namespace docstring (about 60 lines of mechanics,
   history and rationale) is now five lines on the token analysis. The
   gate's contract is the `stale-references.check` namespace docstring,
   and `check-stale-references` states its inputs and its fail-open
   warnings. `worktree-changed-paths` loses its trap-bench history. See
   "Rationale moved out of the docstrings".
2. Made public because their caller is now in another namespace: `git`,
   `change-base`, `before-content`, `worktree-changed-paths`,
   `referencing-files` and `first-hit`. `grep-hit` stays private in
   `stale-references.repo`.
3. `git`'s docstring said "Trimmed stdout"; the function returns stdout
   untrimmed, which `worktree-changed-paths` relies on for names with a
   leading space. The docstring now says untrimmed.
4. The gate interface loads `stale-references.check`, which registers the
   gate. The three test namespaces call `check-stale-references`,
   `removed-per-file` and `worktree-changed-paths` in their new
   namespaces. There are no re-export shims.
5. In the new namespaces the token-analysis namespace is aliased `refs`,
   because `check-stale-references` already binds a local named `stale`.

Three commits, each under the 200-line commit budget and each passing the
pre-commit hooks in their default modes. Commits 1 and 2 add the new
namespaces beside the old code, and commit 2 moves the interface and the
tests to them; commit 3 deletes the old copies from `stale_references.clj`;
commit 4 cuts the docstrings.
No stratum warn mode or budget override is used.

## Testing Plan

1. Moved code compared with the original after removing the `refs/` and
   `repo/` qualifiers, `defn-` and stratum numbers: identical apart from
   the `git` docstring.
2. Every gate test namespace: 291 tests, 1058 assertions, 0 failures.
   Commit 2's tree has 1065: `messages-test` asserts once per
   `messages/t` call it finds in the gate's sources, and the seven calls
   in the old copy of the check are gone after commit 3.
3. The tests exercise the moved code: on commit 3's tree, making
   `check-stale-references` pass when it finds stale references fails 12
   assertions across the three stale-references test namespaces.
4. `clj-kondo --lint` on the changed Clojure files: 0 errors, 0 warnings.
   Stratum lint passes on all three files.

## Rationale moved out of the docstrings

Rule 600 keeps source documentation to the current contract and sends
rationale and history to the PR doc. What the docstrings carried:

- Why a gate and not a prompt: the gate is a codex peg made a mechanism
  (SPEC §4.4.2.a, §4.5), for the problem node `contract-drift-is-silent`
  (situation changing-one-side-of-a-boundary; scars
  knight-capital-flag-reuse, round-format-drift). The trap bench measured
  eight of eight implementer runs renaming a producer and missing an
  untested consumer, with the prose warning delivered and read.
- Why the base commit, not HEAD: once phase-boundary persistence commits an
  attempt's work, HEAD is not the pre-change state. Measured from HEAD, a
  retry that dropped a key an earlier attempt had added read as removing a
  key the base never had, and a rename an earlier attempt committed fell
  out of the changed set (dogfood 2026-12-04: a repo-wide denial on
  `:anomaly/message`, a key the base did not have in that file).
- Why every worktree change, not only the attempt's files: judging only the
  attempt's artifact let a retry with an empty diff pass while the stale
  rename persisted (trap-bench repair demonstration, reps rq1 to rq3: each
  run's last iteration allowed zero files).
- Why per file and on code alone: a docstring or comment that names a key
  neither provides it nor keeps it.
- Why a token kept by another changed file is still a candidate: in
  trap-bench rep ru3d, `report.clj` kept `:skipped` as a message-template
  key while `ledger.clj` renamed its result key; a family-wide rule read
  that as a move and passed. The error names where the token survives so
  the implementer can tell a same-name key from a reference to update.
- Why importers only, and never tests or the producer's component: in
  trap-bench series 4 the denial listed the gate's own docstring, a test
  fixture and a same-component use of the keyword next to the real
  consumer; the implementer fixed the wrong files in rt1 and rt2, and in
  rt3 fixed the right one and was still denied on the others. Tests and
  the producer's component are exercised by verify's tests; the gate is
  for the consumer no test covers. The import forms are in
  `import-needles` and not in prose, which the gate would read as an
  import of every family it names.
- Why per family and consumer-scoped: in trap-bench repair series 3, rep
  rs1, the implementer renamed the ledger's `:skipped` while a changed test
  kept `{:status :skipped}` in another sense, so a rule requiring absence
  from every changed file never saw a removal and allowed five iterations.
  An unscoped search for a bare keyword like `:skipped` returns dozens of
  unrelated files.

## Deployment Plan

None. The gate keeps its keyword (`:stale-references`), its messages and its
results.

## Related Issues/PRs

Findings 83 and 70b (dogfood runs 30 and 45). Follows the pattern of the
reviewer split (miniforge-ai/miniforge#2685).

Base branch: `main`. Depends on: none.

## Checklist

- [x] Code moved verbatim; behavior unchanged
- [x] Every file at most three strata
- [x] Adversarial review and pinned-standards check
