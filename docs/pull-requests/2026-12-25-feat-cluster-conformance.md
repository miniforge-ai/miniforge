<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: the hosting-target suite checks the cluster

## Overview

`bb qualify hosting-target/conformance` now runs the cluster's checks, so one command covers
every need of the contract. Part of #2734.

## Motivation

The cluster had a gate of its own, run by another command from another project. The suite
reported one cluster row that never ran.

## Layer

Application: the `hosting-target` component, which only qualification runs use. No shipped
product changes.

## Changes in Detail

1. `cluster.clj` and `config.clj` move from the `agent-environments` project's tests to the
   `hosting-target` component. The cluster gate's own command uses them from there and works
   as before.
2. `cluster_checks.clj` is new. It holds the names of the checks, which the gate and the
   suite share, and the rule for an answer that can be read. The names of the provider
   contract's nine checks are new to it.
3. `cluster_fixture.clj` is new. It runs the provider contract, the refusal checks and the
   egress checks, and gives one result per check.
4. `needs.clj`: the cluster gets that fixture. Every need has one now, so `suite.clj` loses
   the case for a need without.
5. `local.clj`: the adapter `cluster`, miniforge's Kubernetes provider.
6. The `qualification` project gains the eight bricks the provider needs.
7. The gate's `messages.clj` is now `gate_messages.clj`. The component has a `messages`
   namespace, and both are now on one classpath.
8. `hosting-target-contract.md` describes the cluster's entry in a target file.

### Decisions

1. **The gate's own command stays.** Owners have target files in its format. It reports one
   row per suite and scope, which the suite does not.
2. **The suite runs the provider contract too.** The gate did not. The contract names it as
   the cluster's first fixture.
3. **A check two suites share fails when either fails.** The provider contract and the
   egress suite both check receipts and cleanup.
4. **The local target names no cluster.** A cluster's kubeconfig and server are the
   operator's to give.

## Testing Plan

1. `cluster_fixture_test.clj`: how runs combine, answers that cannot be read, a cluster that
   cannot be named, and the contract suite's second provider.
2. `cluster_contract_integration_test.clj`, in the `qualification` project: the names of the
   contract's checks are compared with what that suite reports on the provider kept in
   memory. It takes 0.2 to 0.5 seconds, too long for a component's test.
3. A target file whose kubeconfig is not there fails every cluster check, with the reason in
   the report.
4. The gate's own tests pass, unchanged.
5. The command ran against a kind cluster (Kubernetes 1.37.0) on a laptop.
   1. With a network policy in each environment's namespace, all 21 cluster checks passed.
      A script put the policy there, in place of the owner's egress controls. The cluster's
      checks took about 11 minutes.
   2. Without the policy, `egress-confined` failed, as it should.
   3. The first run left every row of the report unrun, because a check's detail was not
      plain EDN. The detail is now a list of runs, and a test puts one through the report.

## Deployment Plan

Merge to main. Nothing calls the suite but the command.

## Related Issues/PRs

1. #2734: the contract and its delivery list.
2. #3122, #3142, #3160: the cluster gate.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
