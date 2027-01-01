;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment.interface
  "API surface class 1: the versioned agent-environment contract. A
   controller owns the lease ledger and drives any provider through one
   lifecycle; every call emits a receipt marked `:profile/unqualified`.
   Invalid inputs return an `:invalid-input` anomaly without a receipt."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.conformance :as conformance]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.judge-settings :as judge-settings]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.lifecycle :as lifecycle]
   [ai.miniforge.agent-environment.lifecycle.active-lease :as active-lease]
   [ai.miniforge.agent-environment.lifecycle.cleanup :as cleanup]
   [ai.miniforge.agent-environment.lifecycle.reconcile :as reconcile]
   [ai.miniforge.agent-environment.lifecycle.revocation-publisher :as revocation]
   [ai.miniforge.agent-environment.lifecycle.sweep :as sweep]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.agent-environment.schema :as schema]
   [ai.miniforge.agent-environment.validation :as v]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [clojure.java.io :as io]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as store]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} contract-version
  "The revision every request and receipt names; any other is refused."
  schema/contract-version)

(def ^{:stratum 0} isolation-levels
  "Kernel boundaries a request may require; none is ever substituted."
  schema/isolation-levels)

(def ^{:stratum 0} Request "What a run asks for." schema/Request)

(def ^{:stratum 0} Environment "An acquired environment and its current lease." schema/Environment)

(def ^{:stratum 0} Lease "The fencing token every call after acquire presents." schema/Lease)

(def ^{:stratum 0} Receipt "One lifecycle call's record, refusals included." schema/Receipt)

(def ^{:stratum 0} Capabilities "What a provider declares it can supply." schema/Capabilities)

(def ^{:stratum 0} Command "One command to run inside an environment." schema/Command)

(def ^{:stratum 0} Controller "What `create-controller` returns." v/Controller)

(defn ^{:stratum 0} create-controller
  "A controller over `:provider` that keeps its leases in `:ledger`, a
   `LedgerStore` (see ledger-store); controllers sharing one store
   share its leases. `:clock` returns the current Instant, `:emit!`
   receives every receipt, and `:persist!` stores one artifact
   `(persist! lease path text)` outside the environment, returning its reference or
   an anomaly. A call the ledger cannot record is refused or returns the
   ledger's anomaly, never a result the ledger does not show. A reservation
   carries this controller's claim for `:claim-ttl-ms` (default 15 minutes);
   provisioning starts only while that claim is held, and past it an acquire
   of the same request reconciles the reservation with what the provider
   holds before submitting anything new. `:current-grant` is the trusted
   grant authority: `(current-grant grant-id)` returns that grant as it
   stands now, revocation included, nil when absent, or an anomaly.
   Recovery of bound reservations requires the matching immutable provider
   and a separate (:authorize-recovery? acting scope) callback returning true
   for the binding, original request, generation and grant ID. Serialize
   revocation with reconciliation under the authority fence. Hosted
   controllers supply :model-grant-directory and an independently retained
   :model-authority-pin for the physical store and its local lock domain.
   That store supplies every hosted grant read and write. Operators fence
   the old domain before changing the pin. The trusted
   :verify-model-owner-gone! port verifies that fence for recovery. The
   controller is the layer that checks authority: every call after acquire
   must come from the principal that acquired the environment, and exec,
   copy, export and judge also need the acquire's grant to still authorize
   it when they run. A definitive denial of that grant on a keyed lease
   withdraws the key through NamespaceKeyProvider. An unconfirmed withdrawal
   returns key-revocation-uncertain. Providers check no authority of their own. `:judge`
   overrides the readiness judge's bounds in `judge.edn`, and `:sleep!`
   waits between its snapshots: `(sleep! ms)`, false when cut short
   (default: the calling thread sleeps). A bound that is not a positive
   integer, or an unknown one, is invalid input naming its key. `:spans!`,
   optional, receives each `judge!` call's latency spans then its summary
   (see the latency component) as one vector, after the call's receipt;
   without it the judge times nothing. A throw or an anomaly from it, or a
   span that cannot be timed, is counted in `telemetry-failures`, never
   passed on."
  [opts]
  (or (v/check v/ControllerOptions opts) (v/check judge-settings/Settings (judge-settings/resolved (:judge opts)))
      (controller/create opts)))

(defn ^{:stratum 0} preflight
  "Whether the provider can supply `request` now: `{:preflight/failures
   [reason]}`, empty when it can. Checks identity, not the grant."
  [c acting request]
  (or (v/check v/Acting acting schema/Request request) (lifecycle/preflight c acting request)))

(defn ^{:stratum 0} acquire!
  "The environment for `request`, or a refusal or failure anomaly. The same
   request again returns the same environment; a different request for the
   same run and task is refused. `grant` names a grant that the grant
   authority (`:current-grant`) records as a live root `:effect/provision`
   grant issued to the acting principal whose scope covers the request's
   tenant, run and task; the record decides, not the copy presented. A
   request with `:environment/namespace-key? true` also needs that scope to
   bind it to true and a NamespaceKeyProvider declaring `:capabilities/namespace-key?`.
   A grant that binds it admits only such requests. A provision that stops
   part way is cleaned up and receipted, and returns `provisioning-failed`."
  [c acting grant request]
  (or (v/check v/Acting acting v/MaybeGrant grant schema/Request request)
      (lifecycle/acquire! c acting grant request)))

(defn ^{:stratum 0} start-initial-acquisition!
  "Submit the first standalone shared-kernel allocation under the current
   authority fence. Requires a staged provider and an unused request key.
   After releasing the fence dereference the returned delay to finish
   readiness, settlement and any failure cleanup. An anomaly carrying
   :environment/pre-reservation? true confirms no submission by this call.
   A synchronous :environment/not-submitted? true confirms that the
   provider withheld creation and this controller released its reservation.
   Reconcile any uncertain result without retrying the launch."
  [c acting grant request]
  (or (v/check v/Controller c v/Acting acting v/MaybeGrant grant schema/Request request)
      (lifecycle/acquire! c acting grant request true)))

(defn ^{:stratum 0} readiness
  "`{:readiness/ready? bool}` for the leased environment; refused when its
   namespace now carries another UID."
  [c acting lease]
  (or (v/check v/Acting acting schema/Lease lease) (lifecycle/readiness c acting lease)))

(defn ^{:stratum 0} active-lease
  "The live, ready lease and its expiry. Verify the provider UID and reread
   the controller ledger for the acquiring principal, generation and active
   state. Recheck the provision grant and the ledger after that lookup.
   Returns nil or an anomaly when the lease cannot authorize new work."
  [c acting lease]
  (or (v/check v/Controller c v/Acting acting schema/Lease lease)
      (active-lease/active-lease c acting lease)))

(defn ^{:stratum 0} durable-lease-store? [c]
  (ledger-store/durable? (:controller/ledger c)))

(defn ^{:stratum 0} lease-store-identity! [c create?]
  (let [ledger (:controller/ledger c)]
    (when (satisfies? store/PinnedStore ledger) (store/store-identity! ledger create?))))

(defn ^{:stratum 0} probe-lease-store!
  "Confirm a bounded write beside the lease records; callers bound waiting."
  [c]
  (let [ledger (:controller/ledger c)]
    (when (satisfies? store/PinnedStore ledger) (store/probe-pinned! ledger))))

(defn ^{:stratum 0} pin-lease-controller [c expected]
  (anomaly/let-ok [ledger (ledger-store/pin-store (:controller/ledger c) expected)]
    (assoc c :controller/ledger ledger)))

(defn ^{:stratum 0} initial-acquisition
  "Confirm the first live lease for an untagged shared-kernel request.
   Supply the original provision grant ID and exact request from protected
   admission records. Returns the lease and, when recorded, the workload
   UID for separate verification. A miss never allocates. Recheck before use."
  [c acting grant-id request]
  (or (v/check v/Controller c v/Acting acting :uuid grant-id schema/Request request)
      (active-lease/initial-acquisition c acting grant-id request)))

(defn ^{:stratum 0} observe-initial-acquisition
  "Read-only recovery for trusted controllers. Supply the protected original
   grant ID and request and a pinned lease store. Match the first recorded
   lease to the provider UID and generation even after withdrawal or loss of
   readiness. Bound entries require the same installation and independent
   recovery permission through the observation. This observation grants
   no access. Verify workload identity,
   readiness and current authority separately before any use."
  [c acting grant-id request]
  (or (v/check v/Controller c v/Acting acting :uuid grant-id schema/Request request)
      (active-lease/observe-initial-acquisition c acting grant-id request)))

(defn ^{:stratum 0} placement-lease
  "Recover the exact recorded lease for a trusted placement request, even when expired.
   Requires the original tenant, principal and placement-tagged request."
  [c acting request]
  (anomaly/let-ok [_ (v/check v/Controller c v/Acting acting schema/Request request)
                   entry (controller/entry c (lease/request-key request))]
    (when (and (:environment/placement-id request)
               (= (:acting/tenant-id acting) (:environment/tenant-id request))
               (= (:acting/principal-id acting) (:environment/principal-id request)))
      (if (= request (:entry/request entry))
        (lease/current-lease entry)
        (some (fn [evidence]
                (when (and (= (:acting/principal-id acting) (:principal evidence))
                           (= (lease/request-digest request) (:request-digest evidence)))
                  (:lease evidence)))
              (vals (:entry/released-placements entry)))))))

(defn ^{:stratum 0} placement-absent?
  "Confirm a tagged reservation ended without creating a workload."
  [c acting request]
  (anomaly/let-ok [_ (v/check v/Controller c v/Acting acting schema/Request request)
                   entry (controller/entry c (lease/request-key request))]
    (and (:environment/placement-id request)
         (= (:acting/tenant-id acting) (:environment/tenant-id request))
         (= (:acting/principal-id acting) (:environment/principal-id request))
         (or (and (= request (:entry/request entry)) (= :state/released (:entry/state entry))
                  (true? (:entry/no-workload? entry)))
             (contains? (:entry/no-workload-placements entry) (lease/request-digest request))))))

(defn ^{:stratum 0} abandon-expired-placement!
  "Fence an exact expired placement that is unreserved or confirmed absent.
   The lease-ledger CAS competes with acquisition. A winning reservation
   with an unresolved provider outcome is left to verified cleanup. An
   abandoned request cannot reserve through a stale clock."
  [c acting request]
  (anomaly/let-ok [_ (v/check v/Controller c v/Acting acting schema/Request request)]
    (when (and (:environment/placement-id request)
               (= (:acting/tenant-id acting) (:environment/tenant-id request))
               (= (:acting/principal-id acting) (:environment/principal-id request)))
      (anomaly/let-ok [changed (controller/change-entry! c (lease/request-key request)
                                                         (partial lease/abandon-expired request ((:controller/clock c))))]
        (= (lease/request-digest request)
           (get-in changed [:ledger/after :entry/abandoned-placements (:environment/placement-id request)]))))))

(defn ^{:stratum 0} reconcile-expired-placement!
  "Settle an expired placement's exact stale reservation against its
   provider without reserving or provisioning a new generation."
  [c acting request]
  (anomaly/let-ok [_ (v/check v/Controller c v/Acting acting schema/Request request)]
    (when (and (:environment/placement-id request)
               (= (:acting/tenant-id acting) (:environment/tenant-id request))
               (= (:acting/principal-id acting) (:environment/principal-id request)))
      (anomaly/let-ok [entry (controller/entry c (lease/request-key request))]
        (let [now ((:controller/clock c))]
          (when (and (= request (:entry/request entry)) (lease/expired? request now)
                     (= :reconcile (:decision/kind (lease/acquire-decision entry request now))))
            (reconcile/settled! c acting request entry)))))))

(defn ^{:stratum 0} placement-deleted?
  "True when the exact placement's provider deletion is verified in the lease ledger."
  [c acting lease]
  (anomaly/let-ok [_ (v/check v/Controller c v/Acting acting schema/Lease lease)
                   entry (controller/entry c (lease/lease-key lease))]
    (or (lease/released-placement? entry acting lease)
        (and (= lease (lease/current-lease entry))
             (= (:acting/tenant-id acting) (:lease/tenant-id lease))
             (= (:acting/principal-id acting) (get-in entry [:entry/request :environment/principal-id]))
             (cleanup/verified-cleanup? entry lease)))))

(defn ^{:stratum 0} model-authority-store
  "The verified store identity and path used by the hosted controller."
  [c]
  (:controller/model-authority c))

(defn ^{:stratum 0} model-clock
  "Runtime clock used for the lease and all hosted model authority deadlines."
  [c]
  (:controller/clock c))

(defn ^{:stratum 0} model-dispatch!
  "Admit one trusted synchronous model operation on the live lease and
   retain the admission until the operation returns. A concurrent cancel or
   provision revocation either refuses admission or observes it in flight.
   Persist the effect ID under its recovery lock. Pass dispatch! the
   provision grant ID, a function that returns the earliest live authority
   deadline, the acquired lock identity, and a check that the lock and
   store are still current. The callback returns an anomaly or the
   :call/value and :call/steps for the operation receipt."
  [c acting lease effect-id dispatch!]
  (or (v/check v/Controller c v/Acting acting schema/Lease lease :uuid effect-id fn? dispatch!)
      (lifecycle/model-dispatch! c acting lease effect-id dispatch!)))

(defn ^{:stratum 0} exec!
  "Run `command` in the leased environment: `{:exec/exit :exec/stdout :exec/stderr}`.
   Refused without running the command unless `acting` is the principal that
   acquired it and the grant that authorized the acquire still does now.
   The call is recorded on the lease's ledger entry before it reaches the
   provider and cleared after: when the ledger cannot record it, nothing is
   sent; when it cannot clear it, the entry keeps the call in flight, its
   outcome unknown, and a value the call returned is replaced by the
   ledger's anomaly. A failure the provider marks `:call/may-still-run?`
   also stays in flight, until a confirmed stop or a verified release."
  [c acting lease command]
  (or (v/check v/Acting acting schema/Lease lease schema/Command command)
      (lifecycle/exec! c acting lease command)))

(defn ^{:stratum 0} write-file!
  "Write UTF-8 `text` at absolute `path` inside the leased environment,
   under the same checks and ledger record as `exec!`."
  [c acting lease path text]
  (or (v/check v/Acting acting schema/Lease lease schema/AbsolutePath path :string text)
      (lifecycle/write-file! c acting lease path text)))

(defn ^{:stratum 0} read-file
  "The UTF-8 text at `path` inside the leased environment, or an anomaly;
   under the same checks and ledger record as `exec!`."
  [c acting lease path]
  (or (v/check v/Acting acting schema/Lease lease schema/AbsolutePath path)
      (lifecycle/read-file c acting lease path)))

(defn ^{:stratum 0} persist-artifacts!
  "Copy each path out of the environment to the controller's artifact store
   and record every reference the store accepted on the lease's ledger
   entry. Returns the references in path order, or the first anomaly; when
   the ledger did not record the accepted ones, its anomaly. Under the same
   checks and ledger record as `exec!`."
  [c acting lease paths]
  (or (v/check v/Acting acting schema/Lease lease [:vector schema/AbsolutePath] paths)
      (lifecycle/persist-artifacts! c acting lease paths)))

(defn ^{:stratum 0} artifacts
  "Every artifact reference the ledger accepted from the acting principal
   for the lease's tenant, run and task, in the order stored, including
   earlier generations it held; they travel with the ledger through export
   and restore. Only the principal that acquired the environment may read
   them, and never another principal's; no live grant is needed."
  [c acting lease]
  (or (v/check v/Acting acting schema/Lease lease) (lifecycle/artifacts c acting lease)))

(defn ^{:stratum 0} telemetry-failures
  "How many of `c`'s latency spans could not be timed and batches `:spans!` refused, by a throw
   or an anomaly, and the last of these: `{:telemetry/failures n :telemetry/last anomaly-or-nil}`."
  [c]
  @(:controller/telemetry-failures c))

(defn ^{:stratum 0} judge!
  "The readiness Verdict for the leased environment by `declaration`, or a
   refusal or failure anomaly. The provider, also a `ReadinessProvider`,
   reads its state and runs each check until the declaration's timeout or
   `:judge/max-timeout-seconds`; `command-exit-code` (nil if the requester's
   command did not exit) never makes it ready. Checked and recorded as
   `exec!` is; the receipt carries the verdict's reason. Unless the command
   failed, a snapshot not ready is taken again after `:judge/retry-interval-seconds`,
   up to `:judge/max-attempts`, each rechecked as the first."
  [c acting lease declaration command-exit-code]
  (or (v/check v/Acting acting schema/Lease lease readiness/Declaration declaration v/CommandExit command-exit-code)
      (lifecycle/judge! c acting lease declaration command-exit-code)))

(defn ^{:stratum 0} cancel!
  "Stop admitting new work and ask the provider to stop running work.
   Returns `{:call/outcome o}`: what the provider confirmed, and uncertain
   while an exec or copy admitted before the cancel has not ended; a retry
   stops it again. A stop the provider confirms ends the calls whose end
   was unseen. Only the principal that acquired the environment may
   cancel; no live grant is needed, so work can be stopped after its grant
   is revoked."
  [c acting lease]
  (or (v/check v/Acting acting schema/Lease lease) (lifecycle/cancel! c acting lease)))

(defn ^{:stratum 0} revoke-provision-grant!
  "Trusted control-plane entry point for the authenticated grant owner.
   Pass their established context and the grant id after authorizing
   the intervention; do not substitute another principal's context.
   Commit operator revocation, then enforce it against this controller's
   retained leases for that grant, without waiting for workload traffic.
   Results distinguish a committed revocation from confirmed stops. Retry
   the same grant id to reconcile uncertainty; the original fact is kept.
   This does not release environments or implement N8 full stop."
  [c acting grant-id]
  (or (v/check v/Acting acting :uuid grant-id) (revocation/publish! c acting grant-id)))

(def ^{:stratum 0} finish-cleanup!
  "Run trusted lease cleanup on a separate thread while retaining the caller's interrupt."
  support/uninterruptible)

(defn ^{:stratum 0} release!
  "Deprovision the environment. `{:call/outcome :outcome/applied}` only when
   the provider confirmed every delete; otherwise the ledger keeps it as
   cleanup-uncertain and a later release retries. Only the principal that
   acquired it may release; no live grant is needed, as with `cancel!`."
  [c acting lease]
  (or (v/check v/Acting acting schema/Lease lease) (lifecycle/release! c acting lease)))

(defn ^{:stratum 0} release-if!
  "As release!, with a trusted zero-argument permission check immediately
   before sending a delete, after the ledger takes the intent. Only true
   permits dispatch. Hold the target fence throughout. A refusal leaves
   cleanup uncertain. Supply current authority on every retry."
  [c acting lease permitted?]
  (or (v/check v/Acting acting schema/Lease lease fn? permitted?)
      (lifecycle/release! c acting lease permitted?)))

(defn ^{:stratum 0} memory-ledger
  "An empty ledger store held in memory. It does not survive its process:
   use it for tests and fake-backed runs only."
  []
  (ledger-store/memory-ledger))

(defn ^{:stratum 0} file-ledger
  "A durable ledger store keeping one record file per key under `dir`,
   created on first write. A write returns only once its record is on
   stable storage, and a read returns only acknowledged writes: reading a
   stored key holds its lock, so it needs write access to `dir`.
   Controllers in any process sharing `dir` share its leases. Instants in
   entries read back as Instants. Each write replaces the key's record;
   `journal-ledger` keeps every revision. A key is a vector of UUIDs,
   strings, keywords and integers other than BigInts that reads back as
   written; any other is refused as invalid input, since its file name
   could be another key's."
  [dir]
  (or (v/check v/LocalPath dir) (ledger-store/file-ledger dir)))

(defn ^{:stratum 0} journal-ledger
  "A durable ledger store under `dir` that keeps every revision as a
   hash-chained series of record files per key, appended and never
   replaced. Controllers sharing `dir` share its leases, as with
   `file-ledger`, and refuses the same keys; a record changed, missing or
   out of place makes that key's ledger unavailable."
  [dir]
  (or (v/check v/LocalPath dir) (ledger-store/journal-ledger dir)))

(defn ^{:stratum 0} ledger-history
  "Every revision of key `k` in the journal ledger under `dir`, oldest
   first, as records with `:history/previous` and `:history/hash`, the
   whole chain verified; or the refusal naming the first record that does
   not hold."
  [dir k]
  (or (v/check v/LocalPath dir) (ledger-store/ledger-history dir k)))

(defn ^{:stratum 0} export-ledger-history!
  "Write every key's history in the journal ledger under `dir` to `file`:
   each chain's records as stored, oldest first, with a digest over them
   all, each chain verified whole first. Entries are copied as the journal
   holds them; restore checks them. Stop every controller using `dir`
   first, and keep `file` out of `dir`, which the journal reads as chains.
   Returns `{:ledger-history/keys n :ledger-history/records m
   :ledger-history/digest d}`, or the refusal for a chain that does not
   verify or a directory that cannot be read."
  [dir file]
  (or (v/check v/LocalPath dir v/LocalPath file) (ledger-store/export-ledger-history! dir file)))

(defn ^{:stratum 0} restore-ledger-history!
  "Replay the history export in `file` into the journal ledger under `dir`,
   every writer to `dir` stopped first: append the records `dir` lacks as
   the same bytes, keeping digests and links, after confirming those it
   held are on stable storage. Nothing is written for an export that
   cannot be trusted (`ledger-export-invalid`, naming key and revision
   where one applies), for a `dir` holding a record that differs from the
   export's, or more of them (`ledger-restore-conflict`, each key and revision
   under `:ledger-history/conflicts`), or for a `dir` a journal would
   refuse. Returns `{:ledger-history/written [k] :ledger-history/unchanged
   [k]}`; a refused write returns its anomaly with both lists so far, and
   restoring again finishes the job."
  [dir file]
  (or (v/check v/LocalPath dir v/LocalPath file) (ledger-store/restore-ledger-history! dir file lease/misplaced?)))

(defn ^{:stratum 0} sweep-orphans!
  "Delete every environment the provider holds at one of `acting`'s
   tenant's ledger keys that no generation of the key's entry owns: an
   older generation's, or the entry's own once it is released, as a
   controller that paused after its dispatch check and submitted late
   leaves behind. Each delete is by the observed UID, verified gone, and
   receipted as `:environment/sweep`. Returns `{:sweep/orphans [{:orphan/namespace
   :orphan/uid :orphan/generation :orphan/outcome}] :sweep/unobserved
   [namespace]}`, the second listing namespaces the provider could not be
   asked about, or the ledger's anomaly. Any principal of the tenant may
   sweep; a newer generation and an environment this contract did not make
   are never deleted."
  [c acting]
  (or (v/check v/Acting acting) (sweep/sweep-orphans! c acting)))

(defn ^{:stratum 0} reconcile-stale!
  "Settle every entry of `acting`'s tenant that a replayed acquire would
   reconcile now, without waiting for one: a reservation or cleanup whose
   claim expired, or a cleanup left uncertain. Adopts the ready environment
   a lost response created, deletes what the key left behind under a
   cleanup intent, or releases the reservation; each settle is receipted as
   `:environment/reconcile`. Returns `{:sweep/settled [{:stale/key k
   :stale/state s}]}`, an entry the provider or ledger could not answer for
   carrying `:stale/anomaly` in place of its state, or the ledger's
   anomaly. Any principal of the tenant may run it; a claim still held is
   left to its owner."
  [c acting]
  (or (v/check v/Acting acting) (sweep/reconcile-stale! c acting)))

(defn ^{:stratum 0} export-ledger!
  "Write every entry in ledger store `store` to `file`, one EDN document
   forced to stable storage, with a digest of its records, so a fresh
   service can restore the ledger. Stop every controller using `store`
   first: an entry written after the export is not in it. Keep `file` out
   of every file ledger's directory, whose `.edn` files that store reads
   as its records. Returns
   `{:ledger-export/count n :ledger-export/digest d}`, or a ledger anomaly:
   the store's own, or one for an entry with no single EDN form to write
   or digest."
  [store file]
  (or (v/check v/LedgerStore store v/LocalPath file) (ledger-store/export-ledger! store file lease/misplaced?)))

(defn ^{:stratum 0} restore-ledger!
  "Restore the export in `file` into ledger store `store`, overwriting
   nothing. Every record is checked and every key read before the first
   write, so nothing is written when the export cannot be read, was
   changed after export, or stores an entry under a key its request or
   lease does not name (`ledger-export-invalid`); when `store` holds
   another entry for one of its keys (`ledger-restore-conflict`); or when
   `store` cannot answer. A key already holding the same entry is written
   again, so every key a restore reports was acknowledged by `store` in
   that restore. Returns `{:ledger-restore/written [k]
   :ledger-restore/unchanged [k]}`. A write the store refuses returns its
   anomaly carrying both lists so far, and restoring the same export again
   finishes the job."
  [store file]
  (or (v/check v/LedgerStore store v/LocalPath file) (ledger-store/restore-ledger! store file lease/misplaced?)))

(defn ^{:stratum 0} fake-provider
  "An in-memory provider; `ai.miniforge.agent-environment.fake` documents
   the fault options."
  ([] (fake/create {}))
  ([opts] (fake/create opts)))

(defn ^{:stratum 0} fake-commands
  "Every command a fake provider ran in `namespace`, in order."
  [provider namespace]
  (fake/commands provider namespace))

(defn ^{:stratum 0} run-conformance
  "Run the contract suite. `:make-provider` returns a fresh provider; the
   optional `:make-partial-provider` returns one whose provision fails after
   its first step, and `:await-ready` wraps a readiness thunk until ready.
   Returns one `{:check/id :check/outcome :check/detail}` per check."
  [opts]
  (conformance/run opts))

(defn ^{:stratum 0} run-readiness-conformance
  "Run the readiness port's suite: `run-conformance`'s options and result
   shape, plus `:checks-run`, `(checks-run provider namespace)` returning
   the checks the provider has run in `namespace` (`fake/checks` for the
   fake). Without it the UID check fails: nothing else shows that a
   refused target ran nothing. `:clock-ms`, a no-argument function giving
   milliseconds, times the bounded read; the JVM's monotonic clock unless
   given."
  [opts]
  (conformance/run-readiness opts))

(defn ^{:stratum 0} run-egress-conformance
  "Check that a sandbox reaches only the receivers its run declares: TCP,
   tried from inside one. Takes `run-conformance`'s `:make-provider`,
   `:await-ready` and `:isolation`. Set `:hosted-worker?` for distinct synthetic
   placements that exercise the dedicated worker policy on every lease.
   `:allowed` and `:refused` map a name of
   the owner's to a receiver, `{:receiver/host :receiver/port}`. Without
   one of each the check is unrun: a network that is down would pass, or
   nothing would show what lies outside. A refused one is tried by the
   address the suite finds for it, as a sandbox that may look up no name
   would seem to be kept from it. The sandbox must also not reach
   three other environments, nor the cloud metadata address. One of the
   three is another tenant's, one of its own tenant in another run, and one
   in its own run. `:receivers-in`, optional, names more that it must not reach:
   given a function that runs an argv in the sandbox and returns its
   `exec!` result, nil when there is no sandbox, it returns a map like
   `:refused`.
   `:answers`, optional, says whether a refused receiver answers; unless
   given, the suite's own process connects to it. `:connect` and `:listen`,
   optional, are for an image without busybox's `nc`: an argv that exits 0
   once connected to the host and port added to it, and one that leaves a
   listener running on the port added to it.
   `:egress-check-answer-ms`, optional, bounds the whole check including all
   four acquisitions, readiness waits and probes (default one hour).
   The result shape is `run-conformance`'s. Its detail names receivers as
   the owner did, not by address."
  [opts]
  (conformance/run-egress opts))

(defn ^{:stratum 0} port-anomaly
  "The anomaly a provider returns from a readiness port call for `reason`,
   such as `:anomalies.agent-environment/observe-timeout`, with `data`:
   typed and worded as the controller's own anomalies for that reason."
  [reason data]
  (refusal/reason-anomaly reason data))

(defn ^{:stratum 0} exec-on-workload!
  "Run one private input exchange only on the original workload.
   The provider must confirm the channel and enforce the deadline
   across setup and execution. The Kubernetes private channel accepts
   up to 509 UTF-8 payload bytes. No fallback to unbound execution."
  [c acting lease command uid until]
  (or (v/check v/Acting acting schema/Lease lease schema/NonBlank uid [:fn #(instance? java.time.Instant %)] until
               schema/Command command)
      (lifecycle/exec-on-workload! c acting lease command uid until)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-stored-controller
  "Create a controller for a trusted canonical grant directory. Both
   grant reads and operator revocation use this same store, never a
   caller-selected port. Use the ledger shared by the running workloads."
  [dir opts]
  (anomaly/let-ok [_ (v/check v/LocalPath dir)]
    (let [hosted-dir (:model-grant-directory opts)
          path (fn [d] (.normalize (.toPath (.getAbsoluteFile (io/file d)))))]
      (cond
        (nil? hosted-dir)
        (anomaly/let-ok [c (create-controller (assoc opts :current-grant (partial grant/current dir)))]
          (assoc c :controller/revoke-grant! (partial grant/revoke-stored! dir)))
        (and (string? hosted-dir) (= (path dir) (path hosted-dir)))
        (create-controller opts)
        :else (refusal/reason-anomaly :anomalies.agent-environment/invalid-input {})))))
