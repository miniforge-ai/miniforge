<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# feat(gate): a strict finding scope for the policy gate

**Branch:** `feat/strict-finding-scope`
**Base:** `main`

## Overview

The governance setting `[:policy-judge :policy-judge/finding-scope]` takes a third value,
`:changed-files`. Under it every judge finding in a changed file keeps its rule's
enforcement, wherever it is in the file. The default stays `:edited-lines`.

## Motivation

Under `:edited-lines` and `:edited-forms`, a finding outside the forms a change edits is
a warning, so nobody has to fix what is wrong elsewhere in a file they touch. A
repository that starts clean wants the opposite: a finding anywhere in a changed file
means that something got past the gate earlier. The design is in
`docs/design/strict-mode-and-hygiene-loop.md`.

## Changes in Detail

| File | Change |
|------|--------|
| `policy_pack/finding_scope.clj` | Each scope says whether a finding outside the edited forms is demoted, with the new key `:demote-outside?`. Only `:changed-files` says no. |
| `policy_pack/scope.clj` | `scope-entry` moves each finding to the line it quotes, as before, and demotes none when `:demote-outside?` is false. |
| `governance/policy-judge.edn`, `governance/digests.edn` | The comment names the value. The digest covers the comment. |
| `messages/en-US.edn`, `policy_pack.clj`, N13 delta | They name the value. |
| `policy_pack_scope_test.clj` | Five tests of the value. |
| `work/done/strict-finding-scope.spec.edn` | The spec moves here. |

A finding that the judge graded minor is a warning under every scope.

### Known Limits

The setting comes from the operator's governance config, so it holds for every
repository on a host. `work/repo-finding-scope.spec.edn` lets a repository choose for
itself.

## Testing Plan

1. The five new tests: a finding outside the edited form blocks, one that quotes code the
   base had blocks, one moves to the line it quotes, and one graded minor is a warning
   inside the edit and outside it.
2. The gate's policy pack tests pass under Babashka: 73 tests, 350 assertions. CI runs
   them on the JVM.
3. Seven deliberate breakages of the change each fail a test.

## Deployment Plan

None. To turn it on, set the value in `~/.miniforge/config.edn`:
`{:governance {:policy-judge {:policy-judge/finding-scope :changed-files}}}`.

## Related Issues/PRs

1. #3503 has the design note and the specs that follow this one.
2. Miniforge wrote the code from the spec. Its verify phase then failed on tests of
   `job-runner-environment`, which this change does not touch and which fail on a busy
   host, so the PR was finished by hand.

## Checklist

- [x] Adversarial review of the full diff
- [x] Rules review against `standards/miniforge`
- [x] Tests added
