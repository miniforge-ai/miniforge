<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): re-scope the policy-gate-compiler spec's `:lint` to the declared linters

## Overview

`work/policy-gate-compiler.spec.edn` (tier blocker) still asked to bind the
`:lint` capability to clj-kondo. Since #2793, `:lint` runs the linters a
repository declares in `.miniforge/config.edn`, and the operator's rule is
that linters come from config: "we can't assume clojure for all outputs".
This PR re-scopes the spec to the declared linters and records the N4
§3.1.1 and §3.5.3 conflict that the re-scope exposes. It changes no code.

## Motivation

An agent picking up the spec as written would hard-code clj-kondo in the
`:lint` capability, against the design the operator chose. The spec's
purity constraint ("never the live working tree") also contradicts the
`:lint` capability as it exists: the declared linters run as processes over
the checkout. The operator chose a scoped exception, with the N4 amendment
tracked as its own work item.

## Changes in Detail

1. **`work/policy-gate-compiler.spec.edn`**
   - Title: "Report declared-linter findings per finding, and bind
     `:format` to cljfmt".
   - The header's "What remains" now notes `:lint/required?` (#2805).
   - GROUP 2's `:lint` bullet:
     - The capability runs the declared linters through gate `:lint` and
       never names a tool.
     - A declared linter may name the connector-linter mapping its output
       follows (for example `:output :clj-kondo`). Each error-level finding
       of such a linter becomes its own N4 §3.3.1 finding.
     - A linter with no mapping that fails reports its whole output as one
       finding. A linter that passes reports none, mapped or not.
   - Constraints:
     - The purity constraint becomes the scoped exception: `:lint` may run
       the declared linters, read-only, over the task's current checkout,
       with the declaration read at the task's base commit. It returns equal results for identical artifacts, checkout,
       base and linter, and has no other side effects.
     - New: never hard-code a linter in `:lint`.
     - The tool-gate constraint names gate `:lint` instead of clj-kondo.
   - Acceptance criteria:
     - The clj-kondo binding criterion becomes a per-finding criterion for
       a repository that declares clj-kondo with a mapping.
     - New: an unmapped declared linter that fails yields one violation;
       one that passes yields none.
     - The missing-tool and determinism criteria now name declared linters.
   - Scope adds `components/connector-linter/src` and `.miniforge/config.edn`.
   - The rationale no longer says no lint rule reaches a real tool. It now
     says no pack rule can declare `:lint` or `:format`, and `:format`
     reaches no tool.
   - `:format` still binds to cljfmt; the operator's choice covered `:lint`.
2. **`work/n4-tool-backed-capabilities.spec.edn`** (new, tier medium):
   amend N4 §3.1.1 to state the exception and what determinism means for a
   capability that runs a declared tool. Clarify §3.5.3, whose restricted
   context denies tool use, so a declared-tool capability is not
   nonconformant there, while a pack still never gains capabilities beyond
   the governed run's. Then point the policy-gate-compiler
   constraint at the amended section.
3. **`work/QUEUE.md`**: regenerated with `bb work:queue`. Besides the two
   specs above, the regeneration drops
   `workflow-resume-emits-resumed-event.spec.edn`, which #2553 moved to
   `work/done/` without regenerating the queue. It also moves the
   DAG-orchestration theme section to where the generator now places it.
4. **`work/themes.edn`**: the `:policy-enforcement` completion criterion
   said lint and format are "bound to clj-kondo / cljfmt". It now says
   `:lint` runs the linters the repository declares (no linter is
   hard-coded) and `:format` is bound to cljfmt, matching the re-scoped
   spec. Copilot's review of the second commit flagged the conflict.

## Testing Plan

- Both specs and `work/themes.edn` read as EDN, and `bb work:queue` lists the specs under
  `policy-enforcement`.
- Claims checked against the repository:
  - connector-linter's interface has `get-mapping` and `apply-mapping`, and
    `linter-mappings.edn` has a `:clj-kondo` mapping.
  - `mdc_compiler.rule-config/build-detection-config` emits only
    `:content-scan` or `:custom`.
  - `:format` reads only an injected `:format-check-fn` or the artifact's
    formatted content.
  - An artifact naming one file is linted as that file alone (#2793).

## Deployment Plan

Merges to main. Work specs only; nothing runs differently.

## Related Issues/PRs

- #2793, #2797, #2802: `:lint` runs the declared linters.
- #2805: `:lint/required?`.

## Checklist

- [x] Every factual claim checked against the repository
- [x] `work/QUEUE.md` regenerated
- [x] PR doc
