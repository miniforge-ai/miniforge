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
on one machine, and a conformance fixture. The fixture runs the same checks
against any adapter. A hosting target is a set of adapters plus a passing run of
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
4. Grant the provider account namespace get, list, watch, create and delete.
   Allow pod get, list, watch, create and delete, plus `pods/exec` get and create.
   Allow runtime class get, node list and `/readyz` get. Bind NetworkPolicy create and list through the namespace role
   only. The provider needs no policy update, patch or delete permission.
5. Must refuse the provider account. ValidatingAdmissionPolicies in
   `provider-rbac.yaml` enforce this on Kubernetes 1.30 and later:
   1. Namespace create and delete, pod create and exec outside namespaces
      labelled `app.kubernetes.io/managed-by=miniforge-agent-environment`.
   2. A new namespace that does not enforce pod security `restricted` at
      `latest`, and a pod in a namespace that does not.
   3. A pod that shares a host namespace, mounts any volume but
      `emptyDir` or runs as root. Refuse nondefault seccomp profiles,
      priority above 0 and termination grace over 30 seconds. A workload in a keyed room may also mount its key.
   4. A container that keeps any capability, can escalate privilege, binds
      a host port, or sets its own security options.
   5. A container with a liveness or startup probe, a lifecycle hook, an
      HTTP or gRPC readiness probe, or a TCP readiness probe naming a host.
   6. Pod reads outside the provider's own namespaces. A pod on a runtime
      class, node selector or tolerations outside the settings. Refuse a
      pod with a `nodeName`, affinity, topology spread or scheduler of its
      own.
6. Prevent tenant workloads and other untrusted principals from creating,
   changing or ending workloads in the provider's namespaces. Refuse them
   commands, added containers and connections to pods there. Refuse them
   acting as its account, and making or reading Secrets in its account's
   namespace. Deny them edits to its account and bindings, and to what
   confines its pods. That is admission policies and webhooks, network
   policies, quotas and limits, RuntimeClasses, PriorityClasses, API
   services and nodes. Deny them volumes of a node's disk. The owner's
   administrators keep those rights. The owner's policy engine enforces
   this, whichever one they use. Kubernetes' built-in `edit` role, granted
   cluster-wide, breaks it: it gives the provider account's token.
7. Must enforce egress policy: a sandbox reaches only the receivers its run
   declares. Another environment, the cloud metadata address and, without a
   namespace key, the Kubernetes API are never among them.
   1. MiniForge checks the policy before launching a hosted worker.
      The target must enforce it from the first packet. Keyed shared-kernel
      rooms keep their separate room and API policies.
   2. `run-egress-conformance` (`agent-environment` interface) tries TCP
      from inside a sandbox on the target's own data path, whoever installs
      the policy. The owner names receivers that a sandbox may reach and
      ones that it may not. Without one of each, the check is unrun.
8. Preflight (`probe`) reports `cluster-unreachable`, `runtime-class-missing`
   or `no-eligible-nodes`. An isolation level whose RuntimeClass is not
   installed fails preflight instead of running on the node default.
9. Conformance: `run-conformance` (`agent-environment` interface) runs the
   provider contract checks against any provider. `bb test:kind` and
   `bb test:native` run them, plus the Kubernetes-specific checks, against a
   cluster named by `MINIFORGE_KIND_*` or `MINIFORGE_NATIVE_*` variables.
10. Refusal checks: `run-refusal-checks` (`agent-environment-kubernetes`
    interface), called as the provider account, asks any cluster for what
    item 5 lists. It makes a namespace per configured isolation level and
    deletes each, and no pod runs.
    Each check also asks for the provider's own object, which must be
    admitted. The owner names a RuntimeClass outside the settings, so that
    each isolation level has another class to be refused. Grants of single
    objects by name are read from the API server's own list. The check of
    them is unrun on a cluster that cannot list every grant. For item 6 the
    owner gives a way to call as each principal to try. Without one that
    check is unrun. Each principal's grants of single objects are tried by
    name too, under the same rule.

#### Hosted native worker egress

Supply `:kubernetes/worker-egress` in trusted provider settings. The following
addresses are fictional. Use the same configuration for `install-access!` and
`create-provider`. Reinstall access after changing endpoints and drain old leases.

```edn
{:kubernetes/worker-egress
 {:gateway [{:ip "192.0.2.4" :port 8443}]
  :dns [{:ip "192.0.2.53" :port 53}]}}
```

Both lists must contain exact IPv4 addresses and numeric ports. Choose only
the approved gateway behind the runner's gateway URL and the cluster resolver.
The gateway gets TCP and DNS gets TCP and UDP. Each rule pairs one /32 with one
port and protocol. Never derive destinations from a job or worker input.

The hosted runner tags each placement, including fresh checkpoint successors.
Without settings, the provider refuses the placement. Before creating its pod,
the provider creates and reads back one egress policy covering every pod in
the lease namespace. It denies all other egress. Admission checks the configured
destinations and the lease identity. The provider rejects any second policy
because Kubernetes combines grants across policies.

Readiness, recovery, commands and file operations check the live policy set.
The original workload, policy, placement, namespace, generation and cluster must match. A failed or incomplete read
blocks launch.
Cancel and release retain their identity checks so drift cannot prevent cleanup.
Ordinary untagged qualification environments still exercise the target's own rules.

The platform must exclude other writers, protect the admission parameter and
prevent policy deletion while workers run. API reads and exec are separate
operations. Qualify the CNI on the actual dedicated runtime, including startup,
Service address translation, TCP and UDP DNS and gateway access.
Confirm denial of paths to node services, metadata, the API and other tenants. Verify that DNS cannot
relay arbitrary traffic. Run the owner checks below as well. Their TCP probes
alone cannot establish worker enforcement or UDP behavior.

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
3. Local adapter: `registry-gateway`, an HTTP server that miniforge runs in
   front of a registry only it can reach. It issues the credentials and
   checks every request. A token service would not do: a registry takes its
   tokens until they expire, so a revoked run could go on pushing.
   A target file names it as `ai.miniforge.hosting-target.local-registry/image-registry`.
   Its settings are `:registry/url`, a registry that only this machine reaches,
   and `:registry/login-file`, the file that holds its `user:password` if it has
   one. The checks leave small images in that registry.
4. Must grant: push and pull under the run's prefix, with that run's
   credential, until it expires or is revoked.
5. Refuse repositories outside the prefix and any other run's or tenant's prefix.
   Reject expired or revoked credentials and incorrect secrets.
   Issue credentials only to trusted miniforge code.
6. Conformance: `run-conformance` (`registry-scope` interface) checks any
   adapter. It pushes and pulls through the registry itself, because the
   issuer's word for what a credential may do proves nothing. The adapter's
   owner supplies the push and the pull. They also supply another
   registry's host and a way to put an image anywhere.
   They provide ways to wait out an expiry, cut the registry off
   and ask for a credential as another identity.
   Without one of those five, the checks that need it are unrun.
7. Today nothing issues registry credentials. The Kubernetes provider pulls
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
   3. `PublicationStorage` (`artifact`,
      `interface/protocols/publication_storage.clj`): `create-record!`,
      `read-record`, `record-ids`. Exists. `artifact/publish!` writes an
      immutable artifact through it. The same content may be published
      again; a different content under the same id is refused. Encoding,
      checksums and that comparison are miniforge's, so an adapter only
      stores bytes it cannot change.
2. Local adapters: file and journal ledgers, which survive the process,
   and the memory ledger, which does not and is for tests only. Datalevin
   and Transit artifact stores. A local publication directory, with an
   in-memory fake for tests.
3. Must grant: miniforge's own identity reads and writes its records.
4. Must refuse: a stale compare-and-set on the ledger, a rewrite of a
   published artifact, and any write by a tenant workload.
5. Conformance: three fixtures check an adapter. `run-conformance`
   (`ledger-store` interface) checks any `LedgerStore`: writers race for
   one revision, and one must win. `run-publication-conformance`
   (`artifact` interface) checks any `PublicationStorage`: callers race to
   store one record, and one must win. `run-store-conformance` (`artifact`
   interface) checks any `ArtifactStore`: what it confirms on `close` must
   be there when it is opened next. The adapter's owner supplies how to
   reopen a store, cut it off from its storage, and write as another
   identity. Without those, their checks are unrun, so the memory ledger
   and the in-memory publication fake cannot qualify a target. An
   object-store adapter qualifies by passing them.

### 4. Key custody

Where the key that signs miniforge's runtime authority lives.

1. Port: `KeyCustody` (`runtime-signing`, `interface/protocol.clj`), with
   an in-memory fake. Exists. Grants, effect envelopes and effect records
   sign through `runtime-custody`, which is the local adapter today.
   Choosing another by configuration is planned with the suite command.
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
   fake. The directory adapter is `chained-sink` over `directory-entries`
   and a durable ledger.
2. Operations: `append!` (a record to a receipt naming its sequence number
   and digest), and `read-range` (appended records back, with their chain
   verified).
3. Local adapter: a directory on local disk. Each record is a new file,
   written whole through `file-durability` and then linked into place,
   which fails if the file exists. It names the digest of the record
   before it, so a rewritten or missing record breaks the chain. A chain
   alone cannot show that its newest records were deleted or its last
   record rewritten. So miniforge also keeps a checkpoint in its ledger
   (`LedgerStore`): the newest receipt, and the next record while it is
   being appended. `read-range` checks the chain up to that receipt,
   after a restart too.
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
   gets an empty directory of its own that lasts for the run. It returns the options
   the need's fixture takes, such as `:make-target`. It can add `:close!`,
   which the suite calls after the need's checks, however they end. Settings
   say where a secret is kept, never the secret. The report holds only their
   hash. A function can have the Malli schema of its settings in its metadata,
   as `:adapter/settings-schema`. Settings that do not match it stop the command
   before any check, with an error that names the key.
   With a schema, the function gets an empty map when the file gives no settings.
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
6. The suite runs the fixture of every need. The local target names no
   adapter for two of them, so they are unrun there. The image registry's
   `registry-gateway` needs a registry to stand in front of, and the
   cluster needs a cluster.
7. Each result names its adapter, and records whether that is a miniforge
   local adapter or the target owner's. A run against local adapters
   qualifies the local target only.
8. A target missing a required grant, or granting a forbidden one, fails
   with that need and that check named: `:key-custody/key-export-refused`.

### The cluster in a target file

The adapter `ai.miniforge.hosting-target.local/cluster` is miniforge's Kubernetes provider.
Its settings name a cluster with the `:cluster/*` keys that the next section describes.
The fixture runs three suites as the provider's account:

1. The provider contract, at each isolation level the settings offer.
2. The refusal checks.
3. The egress checks, at each isolation level, and on hosted worker
   placements when the settings have worker egress.

A check passes when it passed in every run of every suite that has it. Its
detail names those runs, and no address or role. When the settings are not
valid, or the kubeconfig does not name `:cluster/server`, nothing runs and
every check fails with that reason.

### Owner-run cluster confinement and egress

The opt-in agent-environments project provides a cluster-scoped gate.
Run from a clean repository checkout:

```sh
cd projects/agent-environments
clojure -M:integration -m ai.miniforge.hosting-target.qualification /tmp/fixture-target.edn /tmp/fixture-evidence
```

The target EDN names a provider-account kubeconfig and context, the exact API
server they resolve, the target's provenance, and the owner-controlled receivers.
The following settings use synthetic names and addresses. Replace them with the
target's actual configuration when running privately.

```edn
{:target/name "fixture-target"
 :target/origin :target/local
 :cluster/server "https://127.0.0.1:6443"
 :cluster/settings {:kubernetes/kubeconfig "/tmp/fixture-provider.kubeconfig"
                    :kubernetes/context "kind-fixture"}
 :cluster/other-class "alternate-runtime"
 :cluster/other-principals {"stranger" {:kubernetes/kubeconfig "/tmp/fixture-stranger.kubeconfig"
                                        :kubernetes/context "kind-fixture-stranger"}}
 :cluster/allowed {"mirror" {:receiver/host "192.0.2.10" :receiver/port 443}}
 :cluster/refused {"canary" {:receiver/host "192.0.2.20" :receiver/port 443}}}
```

The settings merge over the shipped provider defaults. Supply the target's
configured isolation levels, service templates and image as needed. The
other RuntimeClass must be installed and outside the configured runtime
classes. Each other principal is a kubeconfig and context that call as a
principal the owner does not trust. Its calls go to the same server. The
refused receiver must answer the owner-run process before and
after the sandbox attempts. For a hosted target, set `:target/origin` to
`:target/owner`. The egress deadline may be set with
`:cluster/egress-check-answer-ms`.

#### Qualify hosted worker placements

Include `:kubernetes/worker-egress` and the dedicated runtime in `:cluster/settings`.
The gate adds `:egress/hosted-worker` to the ordinary isolation scopes.
It acquires four synthetic dedicated placements through the provider.
The probe tries TCP to every gateway and DNS endpoint before and after
the denied attempts. Its positive controls come from the provider settings.
Keep `:cluster/allowed` for the ordinary probes and supply `:cluster/refused`
for both. Check the hosted scope in `:check/status-by-scope` for confinement,
receipts and cleanup. An absent or unrun scope gives no hosted evidence.

For a disposable test cluster, `bb test:native` runs the same hosted probe.
Use the native installer context, kubeconfig and exact API server.
Set `MINIFORGE_NATIVE_SETTINGS` to the provider settings file with the dedicated
runtime and worker egress. Set `MINIFORGE_NATIVE_REFUSED` to a private EDN file
containing the rejected receiver map, for example
`{"canary" {:receiver/host "192.0.2.20" :receiver/port 443}}`.
Supplying either the worker settings or the receiver file requires both.
The suite installs access and impersonates the provider for the probe.

Run an independent capture at each receiver. Expect two control connections
from the owner process per scope. Distinguish those from any worker connection.
Retain proof of zero worker deliveries, actual DNS resolution over both
protocols and startup enforcement. TCP connection results alone cannot
establish these properties.

#### Read the report

The gate id is `:hosting-target/cluster-confinement-egress`. A passing
report qualifies these cluster checks. Missing receivers or a missing
RuntimeClass probe produce unrun rows, and no unrun row counts as passed.
The ledger, registry, publication, key and audit fixtures are additional
needs for the full hosting-target qualification in #2734. Keep owner-specific
configuration outside the repository and use synthetic names in public evidence.

## Delivery

1. This contract.
2. `AuditSink`: protocol, fake, directory adapter with its ledger
   checkpoint, conformance fixture.
3. `RegistryScope`: protocol, fake, conformance fixture.
4. `RegistryScope` local adapter: a gateway in front of a registry. Exists.
5. Store conformance fixtures for `LedgerStore` and `ArtifactStore`; a
   publication port over `artifact/publish!`, with its fixture.
6. `KeyCustody`: protocol, fake, key-file adapter, conformance fixture,
   and the runtime's signatures made through it.
7. Cluster refusal checks: each forbidden workload and verb, submitted
   through the provider account, is refused.
8. The suite command and its report. Exists; each need joins it with its
   fixture.

## Not in scope

Creating or administering any cloud account, cluster, registry, key service
or log store. Writing a specific cloud vendor's adapter.
