<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Wire native workload placement and credential delivery

This extends the opt-in hosted JobRunner (#2508) with the governed model
authority from #3068 and the existing native Codex worker.

## Composition

Use `job-runner-environment.interface/environment-runner` with the trusted
environment controller, pinned Responses model profile, gateway URL,
credential TTL, and provider function. The job-service project offers
the `:hosted` alias for the adapter. Supply a `:runner-factory` to the HTTP
service composition to construct this runner with its existing queue EDN.

The service-owned `:placement!` port resolves the durable claimed run ID
and published workflow to acting context, exact environment request,
provision and session grants, Codex config, attempt and prompt. It receives
inputs and resource ceilings for the workflow. Use authenticated run
records and server-owned policy to decide identity and authority.

The runner verifies the run ID, dedicated-kernel request, pinned Codex
model and explicit CPU/memory limits before acquiring the environment.
After acquisition it records the exact worker binding in the hosted
authority store and issues its short-lived workload credential. Native
startup reads the bearer through command stdin into the native process
environment. Prompt files, command arguments, the submission record
and public receipts carry no bearer. The explicit hosted Codex version
check remains required.

The trusted `:run-placed!` workflow callback receives the admitted worker
controller, session, acting context and lease. It owns workflow-specific
inspection, artifacts and business acceptance. A completion also requires
observed completed native status. Workload-controlled exit evidence is
not independent business verification. The runner withdraws its
credential and requests verified release on every exit; incomplete
cleanup yields a failed job outcome and remains visible in the
environment ledger. Before acquisition the runner records the unique placement-tagged request
and acting context in a separately anchored partition of the durable hosted
authority store. A durable random generation marker is bound to the root
anchor alongside the physical directory identity. It attaches the lease and reserves the credential digest
before publishing the credential. The controller requires a durable lease
ledger, which a replacement can open to recover the lease. A trusted
supervisor can list pending placements after shutdown or failure and use
`recover-placement!` with the reopened controller. Recovery checks the
original lease-store pin before lookup or release and settles only after
withdrawal and release are verified, or on a durable proof that no workload
was acquired. Placement-issued credentials also require the original lease
store pin in independently composed model gateways. The same per-bearer lock
fences issuance and withdrawal, and bounded placement ledger probes gate
startup and hosted write readiness along with a bounded root-authority and
lease-store write
probe. The full pinned model spend store must also remain current. The
hosted authority binds the lease store to its durable generation
marker. The placement runner checks that generation on every lease ledger
read or write, including reservation before provider provisioning. Probes use
a separate file outside lease records and history.
Each placement operation revalidates its acknowledged root anchor.
Pre-start cancellation retains its job-store, ownership and target checks
while runner readiness is unavailable. Concurrent probes share one bounded
result. Cleanup closes the placement to new credential reservations before
withdrawal, and verified release evidence survives a replacement generation.
An unconfirmed credential creation can be durably superseded by withdrawal,
and an unconfirmed digest reservation can be closed without issuing a bearer.
An unconfirmed placement intent can be retried or durably abandoned before
acquisition, and an acknowledged intent cannot be claimed twice.
Governed worker streams remain within the lease, are omitted from raw
artifact exports and have sanitized native operation failures.
The runner's queue, claim and shutdown semantics use the existing
JobRunner adapter.

## Verification

- Shared JobRunner conformance against the environment-backed adapter.
- Fake placement with real durable grants and hosted authority, checking
  the issued bearer at the model gateway and its withdrawal after launch.
- Refusal of a different run, resource limit or worker selection.
- Existing agent-worker and job-service tests.

Base branch is `main`, following #3068. Actual Nitro placement and
design-partner execution, durable host-side session recovery, long-running
credential renewal, and cancellation qualification remain tracked in #2510
and #2515.
