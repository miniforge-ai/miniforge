<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Run a reviewed local orders acquisition

## Overview

The internal orders worker pairs the installed provider with the
resolver for one approved local create. A successful acquisition
starts the seeding phase. It grants no application access.

## Motivation

The worker holds the original admission permit while it confirms
the request and commits the launch. Taking another permit inside
that check can reject a valid request on a single-permit store.

## Changes in Detail

Before dispatch, reopen the original admission and its signed placement
approval under the service lock. Derive the local provider from the
verified input, explicit settings and installed credential. Recheck
the live session, signed decision, cancellation and provider binding
before the readiness probe. Run the read-only probe outside the lock.
Require the original session data. Recheck each object permission
with the current checker even when its function instance changes.

Include the approved kube-system namespace UID in the signed statement.
The guarded provider checks that UID on both live probes and again
on the pinned API endpoint used for the namespace create. After the
controller probe and cluster check, reconfirm the approved placement
under the service lock immediately before submitting the create.
During recovery, check the approved cluster even when the original
create returned no namespace UID. Retain one flattened context with the original proxy and embedded
TLS trust. Supply it to each call in a private temporary file and
remove the file when the process returns. Other installations keep
their existing behavior.

Report a guarded refusal as a definite failure only when the provider
sent no create and the controller confirmed release of its reservation.
Keep a lost create reply or a missing release acknowledgement uncertain.

During dispatch the issuer validates the original admission under
its existing permit. The resolver independently checks the pinned
approval, credential, target and current permission under the lock.
Never substitute another provider or grant.

## Testing Plan

Use a single admission permit, a private file ledger and a simulated
provider. Refuse missing approvals, stale policy, the wrong session
and another owner. Withdraw authority while attaching the controller.
Fail the probe, change the target settings, cancel during the probe
and replace the signed decision before handoff. Check the journal
and the available permit after dispatch. Script the Kubernetes runner
to change clusters and withdraw authority during the second probe.
Change the configured endpoint after reading the cluster identity and
check the create uses the same endpoint as the identity read.
Lose a create response, redirect recovery and withhold the release
acknowledgement in separate tests. Change the proxy and trust data
after lookup. Check the create receives the original transport.
Rebuild the provider with submission disabled after a lost namespace
reply and after lease publication. Require the original store, binding
and independent decision. Confirmed absence settles only the reservation.
Only a confirmed original lease can resume seeding.
Confirm that a release error retains the ledger diagnostic.

## Deployment Plan

Keep the entry point internal to the explicitly installed orders
worker. Supply the registered session resolver, a protected installation
and a pinned lease store. Use a protected temporary directory and
a dedicated context with HTTPS, explicit CA data and static credentials.
Guarded acquisition rejects file tokens, plugins and disabled TLS checks.
Verify the cluster UUID independently. During trusted installation
review the exact UTF-8 output of `kubectl config view --minify --flatten
--raw -o json` for the selected context with kuberc disabled. Compute
`ai.miniforge.content-hash.interface/content-hash` on that string,
including its trailing newline if present. Protect this material and
never log it. Supply the approved digest as `:transport-hash` when
signing and reopening the admission. A changed transport requires
new approval. Verify the digest before either live probe. Install a static identity and
a dedicated mode 0700 POSIX runtime directory with protected ancestry.
Pass the directory as `:transport-directory`. Use separate, flat POSIX
directories containing only regular files. Keep ancestry and mount
topology fixed. The worker checks directory identity across bind mounts
and refuses child directories, links and unreadable entries.
Keep the runtime directory local to a single host
and PID namespace. Each worker reaps abandoned configurations before
use. After staging the namespace command, check approval again before
starting the runner.
Bind `:session-until!` to `(partial registry/session-until! ports)` for
the local session registry. Look up the original session's absolute
expiry by its verified ID. The clock sample after the last cancellation
read and endpoint check must precede both session and placement expiry.
The worker checks for interruption after sampling the clock. Serialize
changes to endpoint trust under the same submission fence. The host must
keep the decision stable until the namespace submission returns.

Require `:exclusive-endpoint?` to verify the cluster UUID and approved
transport digest against trusted installation records before loading
the transport and on each staged call. Only accept an endpoint whose
TLS identity belongs exclusively to that cluster throughout the call.
Reject shared trust, delegated routing or proxies that could authenticate
another cluster. Reading the namespace UID cannot enforce this property
across separate connections.
Guarded calls ignore inherited proxy variables and kuberc preferences.
Each call removes its temporary copy of the approved configuration.
Provide the original acting context and a trusted review lookup.
The lookup must verify the input and provider settings against the
approved installation each time. Reconcile a prior effect before
considering dispatch. Legacy approvals without a cluster UID require
a separate reviewed admission. A blocked request cannot prove the
absence of an earlier submission.

The reservation stores a digest of the signed cluster, approved
transport and workload profiles before submission. Keep the original
image, services, probes and runtime placements. A changed profile
cannot authorize adoption or removal. Loss of endpoint trust before
a staged invocation returns a typed refusal without running kubectl.

After a crash, call `orders-runtime/recovery-provider!` under the
recovery fence. Supply the original trusted worker configuration,
admission basis, authenticated review input and settings. Read the
recovery binding from the pinned reservation. Restore the
installation and credential paths, target, tenant, approved cluster,
transport hash, private transport directory and endpoint check. The
builder restores the generated services and PROBE_DIGEST and disables
namespace submission. Do not use the review settings alone. A missing
provider or a failed read leaves the operation pending.

Reconcile outstanding acquisitions before rotating credentials or
changing kubeconfig. Rotation can change the flattened output even
when the cluster stays the same. A new approval cannot replace the
transport hash in an existing reservation. If planned rotation must
overlap recovery, retain the protected approved configuration and a
credential that remains valid for that recovery. Never use a revoked
credential. Keep unresolved reservations pending.
Supply a separate `:authorize-recovery?` to `create-stored-controller`
and the worker runtime. Confirm the binding, request, grant and
generation even if launch permission expired or the UID is missing.
Run the stale reservation sweep under the service fence. For a stored
lease, release the fence before calling `worker/recover!` so the
worker can acquire operation ownership first. Wrap the attached
`:probe!` to take the same fence through authorization and observation.
Keep mismatched reservations pending.

Handle a late acquisition under separate containment and cleanup
authority. Require independent seed verification and an access
decision before use. No route starts a worker automatically.
For rollback stop new dispatches, retain all records and continue
reconciliation and separately authorized withdrawal.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Placement approval](https://github.com/miniforge-ai/miniforge/pull/3770)
- [Provider preparation](https://github.com/miniforge-ai/miniforge/pull/3766)

## Checklist

- [x] Verify the original admission and durable approval.
- [x] Check the current permission again during dispatch.
- [x] Keep access and cleanup independent.
