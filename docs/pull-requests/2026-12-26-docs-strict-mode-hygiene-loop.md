<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# docs: design and work specs for strict mode and the hygiene loop

**Branch:** `docs/strict-mode-hygiene-loop`
**Base:** `main`

## Overview

A design note and seven work specs. They cover three things: a strict finding scope for the policy gate, the gate's
warnings in the PR, and a loop that finds and fixes violations in code nobody is changing.

## Motivation

The policy gate blocks on what a change wrote. Code that got past it once, and code that a rule forbids only since the
rule changed, never blocks and is never reported. Both grow with a codebase and its rules.

## Changes in Detail

1. `docs/design/strict-mode-and-hygiene-loop.md` holds the problem, what exists, the design, the cost and the order.
2. `work/strict-finding-scope.spec.edn`: the finding scope `:changed-files`, under which any finding in a changed file
   blocks.
3. `work/repo-finding-scope.spec.edn`: a repository can ask for a stricter scope than the operator's, and `mf init`
   sets the strict one in a new repository.
4. `work/policy-warnings-in-pr.spec.edn`: the PR lists what the policy gates found and did not block on, and a body
   that GitHub would refuse for its length is cut.
5. `work/verdict-ledger.spec.edn`: a record of the judge's verdicts that outlives a run.
6. `work/scan-judges-the-repo.spec.edn`: `mf scan --semantic` covers the repository a part at a time. Today it judges 5
   files per rule, always the same.
7. `work/run-verdicts-in-ledger.spec.edn`: runs add their verdicts to that record.
8. `work/hygiene-pass.spec.edn`: `mf hygiene` reports the worst rule and, with `--fix`, starts one run that fixes a few
   files.
9. `work/QUEUE.md` is regenerated.

## Known limits

No code changes here. The cost in the design note is an estimate from file sizes and list prices, not a measurement.

## Testing Plan

1. `bb dogfood:check` passes for each of the seven specs.
2. Each function, key and file that a spec names was looked up on `main`.
3. The count of rules and files in the design note comes from the shipped standards pack and `git ls-files`.

## Deployment Plan

Merge. Each spec then runs on its own, in the order the design note gives.

## Related Issues/PRs

None.

## Checklist

- [x] Specs carry the fields that rule 021 requires
- [x] Markdown lint passes
- [x] No code changes
