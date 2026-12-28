<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Wire hosted workload authentication and context policy

The opt-in Codex Responses gateway accepts an opaque, short-lived bearer
issued in trusted workload setup. It binds that bearer to the admitted
tenant, principal, run, task, environment UID, lease generation, worker
configuration and model profile. The credential ledger retains a digest
and the binding. A restart in the pinned lock domain can resume using
the same ledger.

## Compose the hosted gateway

- Open the authority store once and retain its `:store/id`, `:store/backend`
  and `:store/lock-domain` in trusted deployment configuration outside the
  store. Use local storage for the trusted control plane. The backend
  identifies the physical marker and the lock, spend, and control
  directories. The lock domain is the Linux boot ID, with a process-local
  fallback on other platforms. Controllers and hosted grant writers use
  one configured domain. Pass the pin as `:model-authority-pin` with
  `:model-grant-directory` to the controller. Fence the old domain and
  verify stored history before repinning a restored store or changing
  domains. A new domain requires operator verification for recovery of
  an existing dispatch. Create
  `worker-model/hosted-authority` with that controller and trusted provider.
  It opens the same pinned ledger for credentials, launch records and
  tenant policy for every gateway using that authority store. Every ledger
  update records a durable publication fence before replacing live data.
  If publication and rollback both fail, all gateways refuse that key.
  A trusted publisher can retry the exact update with its original expected
  revision through any gateway. The retry confirms the pending fence
  before touching live data. Gateways confirm the durable completion
  record and compare its revision and digest with live data before
  accepting the published authority. Use
  `hosted-policy-key` to locate each tenant’s record. Publish policy and
  approval updates through `:write-controls!` with the tenant ID and
  expected ledger revision. The controller and gateway use the verified
  authority tree for grants and cross-process ownership locks. Keep the
  entire `grants/` directory, including `grants/model-effects/` and `grants/model-controls/`, on the
  same authority storage.
- After the host admits a launch, retain its binding and profile through
  the create-only `:record-launch!` port. Issue a credential through `:issue-credential!`
  and pass it to the admitted native process as `MINIFORGE_MODEL_TOKEN`.
  Fence it
  through `:revoke-credential!` when workload setup revokes access.
- Use the gateway's normalization and `worker-model/hosted-scope` to
  prepare the exact provider request. The host classifies the payload and
  returns its labels and independently issued invocation grant in the
  approval. Sign the approval digest with the runtime key. The decision
  binds the model, destination, policy revision, workload and input digest.
- Pass the authority and pinned profile to the existing HTTP base through
  `hosted-handler`. The host owns the audience-specific token delivery
  and supplies the live policy and approval records. The gateway checks
  every label against the tenant's policy for the selected destination
  and model. It records lease admission and verifies that the environment
  still reports the expected UID, generation and readiness before and after
  the lease checkpoint, under one short deadline. A final lease update
  authorizes spend only after the observations and orders it against
  cancellation. The spend claim
  holds the provision, session, invocation, tenant and bearer locks. It
  verifies the published policy and bearer under those locks and uses
  their earliest deadline. Admission leaves the authority records intact.
  On release, a controller verifies the original physical store and local
  lock domain before clearing a stale admission. A replacement on the
  same verified backend can recover it. Recovery across lock domains
  requires the trusted `:verify-model-owner-gone!` port to verify that
  the original owner is gone. Otherwise the admission stays pending.
  Teardown never replays the effect. The
  gateway confirms the claim on disk and rechecks the deadline before
  calling the provider. It confirms settlement before acknowledging the
  outcome. An unconfirmed outcome or an authorized retry that finds
  an existing spend returns its effect ID. Reconcile unknown outcomes
  through the hosted `:reconcile!` port, which takes the dispatcher's
  ownership lock before probing. If a terminal answer is already saved,
  reconciliation confirms it without probing again. Model-dispatch receipts
  include the effect ID to join them to the corresponding spend record.
  An authority outage before the spend claim leaves the proposal retryable.
  If admission fails after the claim and before dispatch, the gateway
  settles the spend as unsent under the same effect ID. A refreshed
  approval can update the same invocation before its provider attempt
  is claimed.
  The hosted profile refuses spend grants with token or cost ceilings.

## Verification

Run `clojure -M:poly test brick:agent-environment:worker-model:worker-model-http:effect-transaction:execution-grant`.
The HTTP fixture uses the actual environment controller, a durable
credential ledger, signed approvals, durable grants and a recording
provider. It covers independent tenant credentials, exact payloads,
label and policy denials, replay, expiry, cancellation and grant revocation.
It also verifies that a concurrent approval withdrawal prevents dispatch and
that a policy revision cannot reopen a completed spend. The grant and
effect tests cover revocation ordering and recovery after a signing outage.

## Related issues

- Continues #2509 after #2948.
- Workload placement and credential delivery are tracked under #2510.
  The platform tracks real storage and network qualification under #2505.
  Supporting a multi-node control plane requires a lock backend qualified
  for all participating nodes.
