<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Hosted native Codex happy-path qualification

This gate covers the service-level happy path in [#2510](https://github.com/miniforge-ai/miniforge/issues/2510).
It creates a generated fixture, submits it through the authenticated job service,
replays the submission key, waits for the job to finish, and compares independent
and service-projected evidence. It attempts target cleanup even on failure.

## Target owner entry point

Use a clean checkout of the merged source. In the target owner's private
Clojure namespace, require `ai.miniforge.hosted-native-qualification.scenario`
as `scenario`, require `ai.miniforge.qualification.interface` as
`qualification`, and supply a deployment factory at the operator boundary.
For example, an owner namespace can define this `-main`:

```clojure
(defn -main [& _]
  (let [result (scenario/run! make-target public-config
                             {:root "../.."
                              :out-dir "../../target/qualification"
                              :command ["clojure" "-M:integration:hosted:owner"
                                        "-m" "owner.qualification"]})]
    (doseq [line (qualification/summary-lines result)] (println line))
    (System/exit (qualification/exit-code result))))
```

Run `clojure -M:integration:hosted:owner -m owner.qualification` from
`projects/job-service`. The owner supplies an alias named `:owner`
in the user-level Clojure configuration that adds the private namespace and
its target adapters to the classpath. Keep these files outside the checkout
so the qualification build remains clean.
The `:hosted` alias includes the existing environment JobRunner and its
placement dependencies. Use `environment-runner` from
`ai.miniforge.job-runner-environment.interface` in the live service ports.
The configuration and any credentials are read privately by `make-target`.

`public-config` is a closed map:

- `:mode` is `:live` for actual target observations or `:synthetic` for fakes.
  Synthetic evidence has the gate ID `:hosted-native/synthetic`.
- `:configuration-sha256`, `:profile-sha256`, and `:factory-sha256` are SHA-256
  digests of the immutable effective configuration, selected profile, and
  owner factory implementation, respectively. Use non-secret configuration
  projections and record their canonicalization in the private runbook.
- `:timeout-ms` is a positive integer. It bounds the interval during which the
  harness polls the service for terminal execution. Target operations must
  themselves have bounded deadlines.

`make-target` is called once with a generated map containing
`:idempotency-key`, `:path`, `:expected`, `:expected-sha256` and `:task`.
The expected content includes a new random fixture identifier. Use a disposable
workspace with no pre-existing fixture. Publish a workflow named
`native-qualification` at version `1.0.0` that takes the `task` input and runs
pinned native Codex 0.177.3 inside the real leased environment. Do not seed the
expected file before the worker runs. The factory returns:

| Key | Contract |
| --- | --- |
| `:ports` | Valid public `job-service/service` ports, with the native JobRunner, durable store, authenticated caller identity, authorizer, and evidence reader. |
| `:material!` | Function of the supplied request map, producing fresh authentication material for the actual request. |
| `:fixture-sha256!` | Function of the run UUID, returning the independently read SHA-256 of the actual fixture bytes retained by the trusted workflow. |
| `:observe!` | Function of the run UUID, reading the trusted retained native/guest/transport/usage records for that run. Return the closed map described below. |
| `:release!` | Function of `{:run-id id-or-nil :idempotency-key key}`. Stop and reconcile any work for this fixture, including ambiguous admissions, revoke placement credentials and independently confirm resource release. Return the closed cleanup proof below. |

The request map for authentication is `{:operation :submit :body json
:idempotency-key key}` or `{:operation op :run-id id}` for `:inspect`,
`:artifacts` and `:receipts`. The factory is trusted to apply the same identity
policy as the deployed service. For signed material, sign the corresponding
`POST /v1/jobs` or `GET /v1/jobs/{id}[/artifacts\|/receipts]` request. The
harness calls the public service functions directly, including authentication
and authorization, without a separate HTTP listener.

The environment JobRunner releases the lease before the service records
completion. The trusted `run-placed!` workflow must therefore read the actual
file before release, independently verify its bytes, and retain the artifact
and observation outside the guest under the run ID. The job's artifact collection
must contain the artifact reference for the fixture, and the service's receipt
collection must refer to the immutable trusted tool and usage records. `:observe!` returns `:run-id` (UUID),
`:lease-sha256`, `:session-sha256`, `:process-sha256`, `:guest-sha256`,
`:tool-sha256`, `:usage-sha256` (hex SHA-256 digests), `:governed-requests`
(positive integer from the gateway), `:codex-version` (`"0.177.3"`) and
`:agents-api-absent?` (true only with observed proof). Verify guest identity,
lease/session/process binding, native version and traffic in trusted records
before returning this map. Missing evidence must remain absent. Retain the
original details privately and give each public digest its corresponding
sanitized receipt. Never use the worker's own claims as these observations.

`:release!` returns the input run ID and idempotency key, plus
`:receipt-sha256`, `:released?` and `:credentials-withdrawn?`. The latter two
must be literal true to pass. If the factory fails before returning, it owns
cleanup of anything it provisioned. Cleanup must handle nil run IDs and
partial launch failures. For successful jobs, verify the already recorded
release without acquiring or re-creating resources. The harness calls it once
even after a failed probe.

## Evidence and remaining live rows

The gate uses the public qualification harness and writes EDN and JSON under
the requested output directory. The report contains the command, Git source,
fixture and configuration hashes, timestamps, row results, public run/artifact
IDs, bounded success facts and receipt digests. Supply a public command without
private configuration paths or secrets. The qualification harness rejects an
unpinned build as incomplete. Publish the sanitized report, the three public configuration digests and the
matching sanitized supporting receipts in #2510. Keep raw target records private.

A passing live happy-path report covers authenticated service admission,
same-key replay, single completed attempt, fixture result, correlated native
and transport receipts, and verified cleanup. A retry of the service submission
is separate from recovering a lost native worker launch. A fake or local run
only provides synthetic evidence. The target owner must still qualify Nitro
placement and two-lease isolation, lost native launch and session recovery,
steering and renewal across a real expiry boundary, independent business
acceptance and portable continuation, adversarial authority/effect boundaries,
usage and budget semantics, and cancellation/controller-loss settlement through
the remaining #2510, #2509, #2515 and #2734 gates.
