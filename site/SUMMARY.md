<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Miniforge improvement catalog

Updated 2026-12-08T21:32:57+00:00

21 mechanism cards; 4 suggestions for direct review.

## 1. Platform-aware workspace write sandbox

Could limit filesystem effects of agent tool execution in addition to admission-time authorization.

Prototype a restricted provider and test direct writes and child processes against allowed roots, traversal, symlinks, exact-target approvals and unavailable runners. Verify revocation still blocks exec while cancellation and release remain possible.

## 2. Rank repository context using symbol-reference graphs

Could improve selection of repository context for an SDLC task under a fixed context budget.

On a labeled set of repository tasks, compare relevant-file recall and context size against the existing repo-map selection at the same token budget. Include unsupported languages, ambiguous symbols, empty graphs and changed blobs.

## 4. Detect workflow cycles without hydrating graph objects

Could validate large or serialized dependency graphs without recursive traversal or node hydration.

Compare the candidate with the current validation path, if one exists, on empty graphs, disconnected components, self-loops, long chains and cycles. Confirm all declared nodes are visited and callback failures remain distinguishable from an acyclic result.

## 5. Parallel dataset evaluation with per-example results

Could give candidate comparisons reproducible per-example evidence rather than aggregate metrics alone.

Run the same labeled, side-effect-free cases through baseline and candidate, retain case-level outputs and failures, and feed comparable scores to the comparator. Test empty datasets explicitly without inventing an aggregate, and compare sequential with bounded parallel execution.

