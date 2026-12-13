<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Agent-worker controller, lifecycle and fake worker

## Overview

Second of three stacked PRs for the issue #2439 agent-worker contract (pilot slice D2): the worker
protocol, a controller that records each submission before the worker starts, the session-checked
lifecycle, and an in-memory fake worker. API surface class 1: in-process EDN.

## Layer

Application. Builds on the agent-worker contract, which is merged to main.

## Motivation

Retries must reconcile with an existing session rather than launch another worker; an explicitly
selected worker that is missing or fails preflight must fail rather than be replaced; and a worker
that outlived its lease must not keep acting.

## Changes in Detail

1. `interface.protocol/AgentWorker`: `capabilities`, `preflight`, `start!`, `inspect`,
   `send-input!`, `request-cancel!`, `artifact-paths`, `usage`. Workers run every command through
   the environment lifecycle, so a stale lease stops them.
2. `controller`: the submission ledger, written with `swap-vals!` before the worker starts. A record
   keeps the submission's identity (binding, config and the prompt's content hash), not the prompt
   text, and the sessions of earlier turns. `create-controller` checks `:environment` against
   `env/Controller`, a schema this PR adds to the agent-environment interface, so wiring that is
   not an environment controller fails as invalid input instead of later with an exception.
3. `lifecycle`: `start!` admits, preflights the selected worker (never another), records and
   starts; an identical resubmission returns the recorded session or start failure without a new
   preflight, or a retryable `start-in-flight` while the launch has not settled. A start whose launch
   checks fail re-reads the record first, so an identical start that recorded a session meanwhile
   is returned instead of that failure. Session calls check
   the session is the recorded one, its tenant and principal, that its worker is still registered
   (else `worker-unavailable`, with no other worker standing in), and that the lease is current; a
   new turn also needs a ready environment. Artifact collection skips the environment check, since
   the environment allows it after expiry while the provision grant is live. Steering rechecks that
   the worker can enforce or observe the configured budget (before calling it) and the spend grant,
   needs inspection to show the turn ended, and reserves the turn so one caller starts it. Cancel is
   a request that `inspect` confirms; usage is normalized, and a worker's usage error is returned as is.
   `persist-artifacts!` persists what every turn of the attempt wrote: steering replaces the
   recorded session, so the earlier turns' paths come from the record, not the latest session.
4. `fake`: in-memory worker that writes its input into the environment; with
   `:cancellation/none` it requests nothing.

## Testing Plan

Over the fake environment and fake worker: reconcile without relaunch, conflicting resubmission,
no substitution for a missing or failing worker (also for a recorded session whose worker is no
longer registered), stale lease for new attempts and old sessions,
spend-grant budget rules, unknown and partial usage, steering, cancel and artifacts, a worker
without steering, another tenant's or principal's session, a retry while starting or after preflight
starts failing, steering under an expired grant, an unsettled turn, an unready environment or
another caller's reservation, a worker without cancellation, a usage error, artifacts after the
environment expires, both turns' files persisted from a steered session, no prompt text in the
ledger, a worker controller refused for an `:environment` that is not an environment
controller, steering refused `budget-unenforceable` once the registered worker cannot observe the
configured budget, and a start whose checks fail after an identical start recorded its session
(forced by redefining the launch check) returning that session. The environment test checks a built controller matches `env/Controller`.

Merging main: the environment controller now requires a ledger store and a grant lookup, so the
test fixture passes `env/memory-ledger` and looks up the provision grants it issued. The
environment now exports artifacts only while the provision grant still authorizes it, also after
the environment expires, so the fixture's environment expires before its grants and the
after-expiry artifacts test runs in that window.

Known limit: after the environment's lease expires, a worker-level cancel is refused, since it
checks the lease and native workers cancel through `exec!`, which the environment no longer admits.
The environment's own `cancel!` and `release!` are admitted after expiry and stop every process in
it. Routing a worker cancel after expiry to the environment's `cancel!` is a follow-up.

## Deployment Plan

Nothing deploys. The submission ledger is in memory and keeps one record per admitted attempt for
the controller's lifetime. Nothing removes a record: a retry that arrived after removal, while the
environment lease is still current, would launch the attempt again. A durable submission ledger
and its retention rule come with the service wiring under issue #2439.

## Related Issues/PRs

Issue #2439. Builds on the merged agent-worker contract PR. The native-worker PR is stacked on
this one.

## Checklist

- [x] Controller, lifecycle and fake worker with tests
- [ ] CI green, Copilot threads resolved, squash-merged
