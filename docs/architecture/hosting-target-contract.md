<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Hosting-Target Contract

Status: contract, issue #2734 (2026-12-10). Parts marked "planned" have no
code yet. This document is the specification the code follows.

## Boundary

Miniforge governs agent work: what runs, under whose authority, in what
isolation, and with what evidence. It does not create or administer cloud
accounts, clusters, registries, key services or log stores. Whoever hosts
miniforge owns those.

Each thing miniforge needs from a host is a port: a Clojure protocol in
miniforge. Every port has a fake for unit tests, a local adapter that runs
on one machine, and a conformance fixture that runs the same checks against
any adapter. A hosting target is a set of adapters plus a passing run of
the conformance suite. The target's owner writes and qualifies any adapter
miniforge does not ship. No code in miniforge branches on a cloud vendor;
vendor differences live in adapters and their configuration.

Nobody needs a cloud account to build or test miniforge.

## Needs

### 1. Cluster

Where agent environments run: one namespace and one pod per environment.

1. Port: `EnvironmentProvider` (`agent-environment`, `interface/protocol.clj`):
   `capabilities`, `probe`, `provision!`, `observe`, `exec!`, `write-file!`,
   `read-file`, `cancel!`, `deprovision!`. Exists.
2. Adapter: the Kubernetes provider (`agent-environment-kubernetes`). It uses
   standard Kubernetes objects only, so the same adapter serves a local kind
   or K3s cluster and any conforming hosted one.
3. Operations it performs, through the provider account:
   1. Pin the API server (`config view --minify`) and identify the cluster by
      the `kube-system` namespace UID.
   2. Create a labelled namespace and one pod in it; wait for the pod to be
      ready and read its state.
   3. Run commands, write and read files, and cancel work through
      `pods/exec`. There is no `kubectl cp`.
   4. Delete the namespace with a UID precondition, so a recreated namespace
      of the same name is never deleted as the old one.
4. Must grant the provider account (`provider-rbac.yaml`): namespaces get,
   list, watch, create and delete; pods get, list, watch and create;
   `pods/exec` get and create; runtime classes get; nodes list; `/readyz`
   get.
5. Must refuse the provider account. Two ValidatingAdmissionPolicies in
   `provider-rbac.yaml` enforce this on Kubernetes 1.30 and later:
   1. Namespace create and delete, pod create and exec outside namespaces
      labelled `app.kubernetes.io/managed-by=miniforge-agent-environment`.
   2. A new namespace that does not enforce pod security `restricted` at
      `latest`, and a pod in a namespace that does not.
   3. A pod that shares a host namespace, mounts any volume but
      `emptyDir`, runs as root or under a seccomp profile other than the
      runtime default, or runs above priority 0.
   4. A container that keeps any capability, can escalate privilege, binds
      a host port, or sets its own security options.
   5. A container with a liveness or startup probe, a lifecycle hook, an
      HTTP readiness probe, or a TCP readiness probe naming a host. The
      policy's message says probes are exec or TCP only, but a gRPC
      readiness probe passes it today.
   6. Planned in #2743: pod reads outside the provider's own namespaces, a
      runtime class, node selector or tolerations other than the configured
      ones, and `nodeName`, affinity, topology spread or scheduler
      overrides.
6. Must refuse tenant workloads and every other principal the target owner
   does not trust: creating workloads in the provider's namespaces, and
   editing its account, bindings or admission policies. The owner's
   administrators keep those rights. The owner's policy engine enforces
   this, whichever one they use.
7. Must enforce egress policy: a sandbox reaches only the receivers its run
   declares. Enforcement is the target's, for example the platform-owned
   namespace envelope in #2505; the provider creates no NetworkPolicy. The
   egress check stays unrun until it has run against the target's own
   sandbox data path, whoever installs the policy.
8. Preflight (`probe`) reports `cluster-unreachable`, `runtime-class-missing`
   or `no-eligible-nodes`. An isolation level whose RuntimeClass is not
   installed fails preflight instead of running on the node default.
9. Conformance: `run-conformance` (`agent-environment` interface) runs the
   provider contract checks against any provider. `bb test:kind` and
   `bb test:native` run them, plus the Kubernetes-specific checks, against a
   cluster named by `MINIFORGE_KIND_*` or `MINIFORGE_NATIVE_*` variables.

### 2. Image registry

Where a run's built images are pushed and pulled.

1. Port: `RegistryScope` (`registry-scope`, `interface/protocol.clj`),
   with an in-memory fake. Exists.
2. Operations:
   1. `issue!`: a push and pull credential for one run, scoped to
      `<registry>/<tenant>/<run>/`, with an expiry. The tenant and the run
      are UUIDs, so one run's prefix never begins another's.
   2. `revoke!`: end a credential. Returns `:applied` when the registry
      confirmed it, or `:uncertain` when it could not be confirmed. An
      uncertain revocation is retried and reported, never assumed.
   3. `probe`: the registry is reachable and issues scoped credentials.
3. Local adapter, planned: a registry running in the local cluster, behind
   a token service that miniforge runs.
4. Must grant: push and pull under the run's prefix, with that run's
   credential, until it expires or is revoked.
5. Must refuse: any repository outside the prefix, any other run's or
   tenant's prefix, an expired or revoked credential, a credential with
   the wrong secret, and credential issue to anything but trusted miniforge
   code.
6. Today nothing issues registry credentials. The Kubernetes provider pulls
   digest-pinned images only (`PinnedImage` in its settings) and sets no
   pull secrets.

### 3. Durable state

Miniforge's own records and artifacts, kept outside disposable compute.

1. Ports:
   1. `LedgerStore` (`ledger-store`, `interface/protocol.clj`):
      `read-entry`, `write-entry!` (compare-and-set on revision), `entries`.
      Exists.
   2. `ArtifactStore` (`artifact`, `interface/protocols/artifact_store.clj`):
      `save`, `load-artifact`, `query`, `link`, `close`. A mutable store.
      Exists.
   3. Publication: `artifact/publish!` writes an immutable artifact to a
      publication directory. The same content may be published again; a
      different content under the same id is refused. It has no port yet:
      the local filesystem is its only adapter.
2. Local adapters: file and journal ledgers, which survive the process,
   and the memory ledger, which does not and is for tests only. Datalevin
   and Transit artifact stores. A local publication directory.
3. Must grant: miniforge's own identity reads and writes its records.
4. Must refuse: a stale compare-and-set on the ledger, a rewrite of a
   published artifact, and any write by a tenant workload.
5. Conformance: planned. Each adapter has its own tests today, but no
   fixture runs the same checks against any store. One fixture per port
   comes first, publication's after its port; an object-store adapter then
   qualifies by passing it.

### 4. Key custody

Where the key that signs miniforge's runtime authority lives.

1. Port: `KeyCustody` (`runtime-signing`, `interface/protocol.clj`), with
   an in-memory fake. Exists. Grants and effect envelopes do not sign
   through it yet: they still load the key file themselves.
2. Operations: `sign` (bytes to a signature and the id of the key that
   made it), `verify`, and `key-id`. Key material never leaves the
   custody. A key id is public, and one key keeps one id across restarts.
   `verify` answers `true`, `false`, or an anomaly when it cannot tell.
3. Local adapter: `file-custody`, over the owner-only key file from #2269.
   It signs with HMAC-SHA256, so only a custody holding the key can verify.
   It checks the file's owner and permissions on every operation.
4. Must grant: signing by miniforge's runtime identity.
5. Must refuse: export of key material, and signing by any other identity,
   tenant workloads included. The local adapter refuses other users of the
   machine. Another process of the same user can read the key, so it
   qualifies a local target only.
6. Conformance: `run-conformance` (`runtime-signing` interface) checks any
   adapter. What one custody signs must verify through another opened after
   a restart, and altered or foreign signatures must not. The adapter's
   owner supplies how to try an export, and a signature, as an identity the
   target must refuse. Without those hooks, the checks are unrun.

### 5. Audit sink

Where miniforge sends the events it must keep outside its own process.

1. Port: `AuditSink`, in the `audit-sink` component, with an in-memory
   fake. The directory adapter is planned.
2. Operations: `append!` (a record to a receipt naming its sequence number
   and digest), and `read-range` (appended records back, with their chain
   verified).
3. Local adapter: a directory on local disk. Each record is a new file
   written create-only through `file-durability`, and names the digest of
   the record before it, so a rewritten or missing record breaks the
   chain. A chain alone cannot show that its newest records were deleted
   or its last record rewritten. So miniforge also keeps a checkpoint in
   its ledger (`LedgerStore`): the newest receipt, and the next record
   while it is being appended. `read-range` checks the chain up to that
   receipt, after a restart too.
4. The event-stream journal is not the local adapter. It accepts only its
   declared record families (chain, intervention, spec snapshot, OPSV,
   workflow lifecycle), and its listeners are best effort.
5. Must grant: appends by miniforge's identity.
6. Must refuse a rewrite or deletion of an appended record, or detect it on
   read. The local adapter only detects. An identity that can write both
   the directory and the ledger can defeat it, so it qualifies a local
   target only. An object store with retention locks can refuse. Must
   refuse any write by a tenant workload.
7. Conformance covers a rewritten middle record, a rewritten last record
   and deleted newest records, each checked after a restart.
   `run-conformance` (`audit-sink` interface) runs these checks and a
   roundtrip against any adapter. The adapter's owner supplies how to open
   a sink over its storage and how to tamper with what it stores.
8. Today, event-stream sinks are plain functions called after the
   durable commit, best effort (for example `fleet-sink`). They are not an
   audit sink.

## Conformance suite

1. One command runs every need's fixture against one target:
   `bb qualify hosting-target/conformance <target-file>`.
   `resources/qualification/hosting-targets/local.edn` describes miniforge's
   local adapters.
2. A target file is EDN. For each need it names the function that opens the
   target's adapter, and the settings that function takes. The function also
   gets an empty directory that lasts for the run. It returns the options
   the need's fixture takes, such as `:make-target`. Settings say where a
   secret is kept, never the secret. The report holds only their hash.
3. An owner's adapters must be on the classpath. An owner who keeps them in
   their own project runs `ai.miniforge.hosting-target.interface` from there.
   Its arguments are the command that repeats the run, the target file last.
4. Fixtures run their checks through the `conformance` component. The
   cluster's older fixture does not yet. Each check gets a fresh target,
   and one that throws is failed. Its result names the exception's class
   only, since the text can quote a secret.
5. Results go through the `qualification` component (`run-gate!`), one
   criterion per check. A check is `:status/pass`, `:status/fail` or
   `:status/unrun`. Only a pass counts. A need without an adapter, and a
   check that did not run, are unrun and keep the gate from passing.
6. A need whose fixture the suite does not run yet has one unrun criterion,
   so no target passes before the suite covers every need. Today it runs
   the fixtures for key custody and the audit sink.
7. Each result names its adapter, and records whether that is a miniforge
   local adapter or the target owner's. A run against local adapters
   qualifies the local target only.
8. A target missing a required grant, or granting a forbidden one, fails
   with that need and that check named: `:key-custody/key-export-refused`.

## Delivery

1. This contract.
2. `AuditSink`: protocol, fake, directory adapter with its ledger
   checkpoint, conformance fixture.
3. `RegistryScope`: protocol, fake, conformance fixture.
4. `RegistryScope` local adapter: in-cluster registry and token service.
5. Store conformance fixtures for `LedgerStore` and `ArtifactStore`; a
   publication port over `artifact/publish!`, with its fixture.
6. `KeyCustody`: protocol, fake, key-file adapter, conformance fixture.
   Then grants and effect envelopes sign through it.
7. Cluster refusal checks: each forbidden workload and verb, submitted
   through the provider account, is refused.
8. The suite command and its report. Exists; each need joins it with its
   fixture.

## Not in scope

Creating or administering any cloud account, cluster, registry, key service
or log store. Writing a specific cloud vendor's adapter.
