<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(specs): N4 allows a capability that runs a repository's declared tool

## Overview

N4 moves to 0.10.0-draft. §3.1.1 gains a declared-tool exception: a capability
check-fn may run a tool the repository declares, read-only, over the task's
current checkout. Today that is the `:lint` capability's `:lint/linters`. The
declaration, and the repository-local code and configuration the tool runs, come
from the task's base commit; the tool analyzes the task's current checkout.
Determinism for such a capability means equal results for identical artifacts,
checkout, base commit and tool. A missing tool, or one that errors or times out, is still a rule
failure under §3.5.1. Every other check function stays pure.

§3.5.3 now says such a capability is conformant under isolation. The
restricted context still denies a pack's own tool use, and the rule that a
pack gets no capabilities beyond the governed run's is unchanged.

`work/policy-gate-compiler.spec.edn` cites the amended sections instead of the
tracking spec, and `work/n4-tool-backed-capabilities.spec.edn` moves to
`work/done/`. A new work spec,
`work/lint-capability-base-commit-tools.spec.edn`, tracks making the `:lint`
capability meet items 1 and 2: it does neither today.

## Motivation

The `:lint` capability runs the linters a repository declares over the task's
checkout. That is deterministic for a given checkout, base commit and linter,
but it is not pure, and N4 §3.1.1 required every check function to be pure.
§3.5.3 also called any rule that breaks in the restricted context
nonconformant. `policy-gate-compiler.spec.edn` adopted a scoped exception, but
the canon did not state one, so the code and the spec disagreed.

## How this PR was made

A miniforge dogfood run on `n4-tool-backed-capabilities.spec.edn` produced the
first draft. Its implement, verify and review phases passed on the first round;
its release phase failed on a GitHub token check, so the draft was landed by
hand. Review of the draft found four things, fixed here:

- The draft added the exception after §3.1.1's MUST list, which still said
  every check function must be pure and deterministic with no qualifier. Items
  3 and 4 of that list now point to the exception.
- In §3.5.3 the draft appended a paragraph that contradicted the existing one
  ("A rule that breaks when isolated was not conformant") without amending it.
  The existing paragraph is amended instead, and the appended one is dropped.
- The appended paragraph also said "a pack MUST NOT name or run a tool of its
  own" for every pack. §3.5.3's restricted context is a SHOULD for packs below
  `:trusted`, and the work spec did not ask for a new MUST, so the amendment
  keeps the existing strength: the restricted context still denies a pack's
  own tool use.
- The draft recorded the version in a note under the title. N4 records each
  version in its Version History list, so the entry is there instead.

PR review then changed two things:

- Item 1 said reading the declaration at the base commit means the task
  "cannot change which tool runs". The gate runs the declared command in the
  task's checkout, so the command line is fixed but a repository-local tool's
  own code (for `bb lint:kondo-files`, `bb.edn` and `tasks/lint.clj`) is read
  from the checkout, and clj-kondo reads `.clj-kondo/config.edn` from it, so a
  task could edit them to make lint pass without linting. The maintainer
  decided the tool's code and configuration must also come from the base
  commit. Item 1 now requires that, and the sources the tool analyzes stay the
  task's checkout. The gate does not do this yet; the new work spec tracks
  it.
- Item 2 forbade every side effect, which made `bb lint:kondo-files`
  nonconformant: it builds a clj-kondo cache in a temporary directory and
  deletes it after. Item 2 now allows a temporary file outside the checkout
  that the tool removes before it returns, and the same wording is in
  `policy-gate-compiler.spec.edn`.

## Changes in Detail

| File | Change |
|------|--------|
| `specs/normative/N4-policy-packs.md` | 0.10.0-draft: §3.1.1 MUST items 3 and 4 point to a new declared-tool exception; §3.5.3's isolation paragraph covers it; Version History entry |
| `work/policy-gate-compiler.spec.edn` | The purity constraint cites N4 §3.1.1 (v0.10.0-draft) and §3.5.3 instead of the tracking spec |
| `work/done/n4-tool-backed-capabilities.spec.edn` | Moved from `work/`; all four acceptance criteria are met |
| `work/lint-capability-base-commit-tools.spec.edn` | New: run the `:lint` capability's declared tools from the base commit, without writing to the checkout |
| `work/QUEUE.md` | Regenerated with `bb work:queue`; the moved spec leaves the policy-enforcement table and the new one joins it |

## Testing Plan

- Each acceptance criterion of `n4-tool-backed-capabilities.spec.edn` checked
  against the amended text: the exception and its base-commit read (§3.1.1),
  the determinism definition (§3.1.1 item 3), §3.5.3 conformance under
  isolation with the capability limit unchanged, and the
  `policy-gate-compiler.spec.edn` citation.
- The spec's constraints checked: the Version History entry and version bump
  follow N4's own convention; the exception covers only repository-declared
  tools read at the base commit; §3.5.1 fail-closed is restated, not weakened.
- Annex A and §3.5.4 still read correctly with the exception; neither needed
  a change.
- The new work spec's claims checked against main: `lint/command.clj` runs
  each declared argv with `:dir` at the task's worktree, `lint/declaration.clj`
  reads `.miniforge/config.edn` at the base commit, and that file declares
  `bb lint:stratum-files`, which runs stratum-lint `--fix`. Its priority, theme
  and criteria follow rule 021, and `bb work:queue` lists it.
- The work spec's item 2 does not accept the rewriting command's exit code
  over copies: `lint-files!` in `tasks/stratum.clj` fixes before it checks,
  and `test-fixable-file-exits-zero-and-rewrites` shows a fixable SL001 exits
  0 without a report. Its no-write criterion compares file contents, because
  `git status --porcelain` shows an already-modified file the same after a
  rewrite.
- markdownlint passes on the changed Markdown files.

## Deployment Plan

Documentation and work-spec change only. No code path changes.

## Related Issues/PRs

- `work/policy-gate-compiler.spec.edn` adopted the scoped exception this
  amendment states.
- `work/lint-capability-base-commit-tools.spec.edn` brings the `:lint`
  capability into line with items 1 and 2. Besides the base-commit code, it
  covers a second gap found while writing it: this repository declares
  `bb lint:stratum-files`, which runs stratum-lint `--fix`, so the capability
  rewrites files in the checkout. The implement phase's `:lint` gate keeps
  `--fix`.

## Checklist

- [x] Normative spec version and Version History updated
- [x] Work spec moved to `work/done/` and `work/QUEUE.md` regenerated
- [x] PR doc added
