<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(spec): N13 delta for rule-graph policy delivery

## Overview

Add `specs/normative/N13-delta-rule-graph-delivery.md`, a draft amendment to N13, and index it. The delta replaces
frontmatter-keyed prompt injection with a deterministic query over a compiled rule graph. The query key is phase,
task type and changeset. Spec only; no code changes.

## Motivation

The owner's review of miniforge-standards#110 asked why rule delivery is context injection rather than a query for
related compiled rulesets. Measuring the delivery paths on 2026-10-19 found these gaps:

1. 31 rules reached neither the reviewer nor a gate check. For 28 of them review passed no artifact path, so every
   file glob failed. Main has since fixed that part.
2. `alwaysApply` sets default enforcement action and severity. The December re-pin downgraded `:std/clojure` to
   `:audit`/`:low` this way.
3. Delivered rule text carries no rule ids. Review findings cannot be attributed to a rule.
4. Release received about 36.6k tokens, mostly rule bodies. Review received about 44.4k.
5. Rules cross-reference each other (about 97 references), and nothing reads them.

A re-check against main on 2026-12-09 found one more gap (D10). A rule with no file globs is never judged on a
root-level file, yet the gate reports it passed.

## Layer

Specification. Branched from `main` at `a16f06778`; main merged in at `21deea8fe`. No prerequisite PRs.

## Changes in Detail

1. New delta. §2 records the October measurements and is informative. §2.5 records what main has changed since:
   the re-pin, glob-scoped review and release delivery, gate demotion, and the new D10. §4 to §8 define the
   graph, queries, delivery, enforcement invariants and IDE path. §10 stages the work, and §13 lists
   `N13D.RG.*` requirements.
2. Claims about code were corrected against `21deea8fe`. These include the IDE rule paths, `resolve-rules`
   against N4 §5.3.2, the three artifact resolutions, and the gate predicates' location. Also the
   `lookup_policy` plan's backing function, the reviewer split, and which matcher each consumer uses.
3. Review need is tracked apart from the blocking action (§7.2 item 5). A rule whose blocking check is
   deterministic, such as 740, still needs review, and it is `:unenforced` without a reviewer. §6.4 adds a fourth
   fact, `policy/graph-rebuilt`, for §4.4's shipped-graph mismatch. `:repo-types` and `:resource-patterns` are
   deferred to N4, since the gates test neither.
4. `:overflow` in the §5.1 output holds entries with id, Dewey code, class and match reason, not a count. §6.4's
   `policy/guidance-delivered` needs each overflowed rule's placement and class. Only the push block shows overflow
   as a count. Budget rule 1, `N13D.RG.5` and Test Obligation 2 say the same.
5. `SPEC_INDEX.md`: applicability row, amendment table row, N13 summary line, version 0.30.0-draft.

## Testing Plan

Run plainspeak and markdownlint on every touched file. Recompute the §2 numbers with the scripts described in the
delta's Annex A. An adversarial review checked §2 claims against the code before the first push. After merging
main, every code claim and every N1, N3, N4, N12 and N13 reference was checked again against `21deea8fe`.

## Deployment Plan

Documentation only. No runtime behavior or data migration changes.

## Related Issues/PRs

1. miniforge-standards#110 (the trigger).
2. `work/knowledge-mcp-query.spec.edn` (the `lookup_policy` MCP tool plan this delta supersedes).
3. The N11 egress-control delta PR also sets `SPEC_INDEX.md` to `0.30.0-draft`; whichever merges second takes
   the next version.
4. The pack exclude-globs PR routes the semantic judge and the compliance scanner through the gate's glob
   function, which §8 requires and which fixes D10.

## Checklist

- [x] Spec only; no implementation.
- [x] Delta names its base and is indexed.
- [x] Pass prose and Markdown checks.
- Require clean review and all CI checks before merge.
