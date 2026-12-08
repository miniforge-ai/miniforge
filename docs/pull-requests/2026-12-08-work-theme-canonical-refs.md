<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): align theme refs with the current canonical specs

## Overview

`work/themes.edn` anchors each theme to its canonical specs through
`:theme/normative-refs`. Several refs no longer resolve, or name a section
that now covers something else, and one theme restates canonical rules in
wording the canonical specs have since withdrawn. This PR fixes the
themes; the work specs follow in later PRs.

## Motivation

`work-spec-authoring` (Dewey 021) requires every work spec to have a
normative anchor, and most specs get theirs from their theme. A ref to a
missing file, or to the wrong section, leaves an agent conforming to
nothing, or to the wrong contract.

## Changes in Detail

### Refs that no longer resolved

- `:polylith-compliance`: the three `.standards/frameworks/polylith*.mdc`
  refs point at `standards/miniforge/frameworks/`. The standards
  submodule moved there in miniforge-ai/miniforge#975. The header comment
  that cites the authoring rule moves with it.
- `:policy-enforcement`: `specs/normative/N4-delta-policy-compilation-contract.md`
  was reclassified to informative in 2bf49127d and its contracts folded
  into N4 §2.3.2 (Enforceability) and §2.3.3 (Rule Provenance). The
  supporting refs are now those sections, N4 §5.4 (Gate Binding) and
  N13 §4.6 (Compilation obligation, which binds the MDC→pack compiler).
  The informative successor, `I-policy-compilation-contract.md`, says it
  "constrains nothing", so it is not cited.
- `:ariadne-tenancy`: `docs/architecture/ariadne.md` never existed in this
  repo. Ariadne is `docs/architecture/ariadne/tenancy-ownership-access.md`,
  cited at tag `ariadne/v1.6.1` as its `VERSIONING.md` requires. The ref
  keeps §2–§4 and §13.6, and adds the sections the theme's specs depend
  on: §5 (invocation context), §6 (ownership defaults), §9 (migration),
  §11.1–§11.2 (agent principals, delegation). The "registry discipline"
  reading of §13.6 comes from the RFC's contradiction table row 2, which
  the RFC ref now names.
- `:ariadne-tenancy`: the T3 register and tenancy note are in
  `docs/architecture/diagrams/t3-delta.svg`; the README only links to it.

### Refs that resolved to the wrong section

- `:multi-backend-parity`: cited "N1 §2 capsule agent-agnosticism". N1 §2
  is "Core Domain Model" and N1 never uses the word "agnostic". The
  nearest canonical text is N11 §6 "Agent Invocation Model" (the agent CLI
  runs inside the capsule through an injectable `exec-fn`), now the
  primary ref, with N1 §6.1 "Agent Invocation Protocol" supporting. No
  canonical section states that every agent CLI must meet one contract;
  if that is the intent, it needs a normative home.
- `:polylith-compliance`: N1 §4 is titled "Polylith Component
  Boundaries". The ref now names it and adds N1 §8.4 N1.AR.3–N1.AR.6, the
  conformance rules for interface-only access, independent testability
  and strata.
- `:dogfood-resilience`: N3 §3.17 is "Reliability Metric Events". The
  checkpoint and resume events are §3.21 "Workflow Control & Checkpoint
  Events", the section N2 §2.4 and N2.LC.7 cite.
- `:policy-enforcement`: N4 §2.3.1 is now titled "Severity Levels".

### Theme text that restated withdrawn canon

- `:policy-enforcement`: ":error -> block" and the completion criterion
  "a rule with :rule/severity :error blocks" use a value N4 §2.3.1 has
  withdrawn ("MUST normalize `:error` → `:high`"). Both now say a
  `:critical` or `:high` violation blocks. "Keyed off :applies-to
  {:phases}" becomes "through N4 §5.4 gate bindings": N4 §2.3 defines
  `:rule/applies-to` as artifact types with a separate `:rule/phase`,
  while N13 §4.1 uses `:rule/applies-to` with `:phases`, so the theme
  should not pick one shape.

### Not changed

- Refs to other repositories (`thesium-career`, Thesium Codex) are
  cross-repo by design. `:ariadne-grants` and `:ariadne-adoption` still
  cite Ariadne v1.5 in `thesium-career`; this repo now carries v1.6.1, but
  those themes cover no spec in this pass.
- `specs/informative/I-DOGFOOD-RESILIENCE.md` repeats "N3 §3.17" in its
  header. It is a canonical document, so this PR leaves it alone.
- The `:ariadne-tenancy` criterion that attestation fully resolves T3 #2
  stays. miniforge-ai/miniforge#1795 kept #2 half-resolved for one stated
  reason, that a version integer is an assertion and attestation closes
  it, and it postdates the miniforge-control v2 consume that
  `:ariadne-adoption` records. `t3-delta.svg` still says the "Rust mirror
  still drops four keys" pending that consume. That row text dates from
  miniforge-ai/miniforge#1560, before the consume was recorded; whether
  miniforge-control now reads all four keys is outside this repo. The
  diagram is a canonical document, so this PR leaves it alone.

## Testing Plan

No code changes. Checks run:

- Every in-repo `:theme/normative-refs` `:doc` path resolves.
- Each cited section heading exists in the cited document.
- `work/themes.edn` parses as EDN; `bb work:queue` regenerates the queue.
- `bb pre-commit`.

## Deployment Plan

None.

## Related Issues/PRs

- miniforge-ai/miniforge#975: moved the standards submodule.
- miniforge-ai/miniforge#1751 (2bf49127d): reclassified N4-delta.
- miniforge-ai/miniforge#2684: trimmed landed work from the blocker and
  high specs.

## Checklist

- [x] Every changed ref resolves, and its section exists
- [x] Theme text checked against the canonical clause it restates
- [x] Adversarial review and pinned-standards check
