<!--
Title: Miniforge.ai
Author: Christopher Lester
Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Wire hosted workload authentication and context policy

The opt-in Codex Responses gateway accepts an opaque, short-lived bearer
issued in trusted workload setup. It binds that bearer to the admitted
tenant, principal, run, task, environment UID, lease generation, worker
configuration and model profile. The credential ledger retains a digest
and the binding. A restart can resume using the same ledger.

## Compose the hosted gateway

- Create `worker-model/hosted-authority` with the environment controller,
  durable credential ledger, grant and effect directories, clock and
  trusted provider. Use `hosted-policy-key` to locate each tenant’s record.
  Update its policy and active approvals together by ledger revision.
- Issue the credential through `:issue-credential!` and pass the bearer
  to the admitted native process as `MINIFORGE_MODEL_TOKEN`. Fence it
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
  still reports the expected UID and readiness. The spend claim runs under
  the grant-store lock and checks the current tenant and bearer ledger
  revisions. A release holds the admission until the gateway settles.
  An authority outage before the spend claim leaves the proposal retryable.
  A refreshed approval can update the same invocation before its provider
  attempt is claimed.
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
- Deployment through the environment-backed job runner and proof on the
  Kiddom target are tracked under #2510 and #2505.
