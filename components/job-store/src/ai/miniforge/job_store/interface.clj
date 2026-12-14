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
(ns ai.miniforge.job-store.interface
  "API surface class 1 (internal EDN). Where the hosted job service keeps
   runs and their histories, behind the `JobStore` port
   (`interface.protocol`): an in-memory adapter for tests, and an adapter
   on any `LedgerStore`, durable on a file or journal ledger.
   `check-adapter` runs the conformance checks against an adapter. The
   store does no authorization: it answers for whatever scope or run it is
   named. Functions return a value or an anomaly; none throws."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.conformance-faults :as faults]
   [ai.miniforge.job-store.interface.protocol :as protocol]
   [ai.miniforge.job-store.ledger :as ledger]
   [ai.miniforge.job-store.ledger.entries :as entries]
   [ai.miniforge.job-store.limits :as limits]
   [ai.miniforge.job-store.memory :as memory]
   [ai.miniforge.job-store.refusal :as refusal]
   [ai.miniforge.ledger-store.interface.protocol :as ledger-store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} job-store?
  [x]
  (satisfies? protocol/JobStore x))

(defn- ^{:stratum 0} ledger-store?
  [x]
  (satisfies? ledger-store/LedgerStore x))

(defn- ^{:stratum 0} request-refusal
  [{:submission/keys [request request-digest admission] :as submission}]
  (when (and (contains? submission :submission/request)
             (not (and (= (:run/workflow admission) (:workflow request))
                       (not (anomaly/anomaly? (contract/write-value contract/SubmitRequest request)))
                       (= request-digest (contract/request-hash :submit request)))))
    (refusal/refusal :invalid-input :anomalies.job-store/invalid-input {})))

(defn ^{:stratum 0} memory-store
  "An empty job store in memory. It does not survive its process."
  []
  (memory/->MemoryJobStore (atom {})))

(defn ^{:stratum 0} check-adapter
  "Every conformance check against the adapter `harness` builds, as a vector
   of `{:check/id kw :check/passed? b :check/expected x :check/actual y}`;
   the adapter conforms when every check passed. `harness` is `{:build f}`,
   `(f)` returning an empty store. A harness that can cause a fault adds
   its check: `:crash!`, `(h store run event)` writing `event`'s record for
   `run` as an append does and stopping before the run changes;
   `:cut-off-at`, `(c n)` returning an empty store whose `n`th write fails;
   `:contended`, `(c)` returning an empty store whose every write loses a
   race; and for a durable adapter `:reopen`, `(g store)` returning the
   store reopened."
  [harness]
  (faults/check-adapter harness))

(defn ^{:stratum 0} probe-ledger-write!
  "True after an acknowledged compare-and-set on the ledger a job store uses.
   Every call makes a real write. Use bounded, scheduled probes in a deployed
   service. A refusal or an adapter without bounded probe storage returns false."
  [ledger]
  (and (satisfies? ledger-store/WriteProbe ledger)
       (true? (ledger-store/probe-write! ledger entries/write-probe-key))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ledger-backed-store
  "A job store on ledger store `ledger`, which it shares with no other
   user: durable when `ledger` is."
  [ledger]
  (or (refusal/invalid [:fn ledger-store?] ledger)
      (ledger/->LedgerJobStore ledger)))

(defn- ^{:stratum 1} refusal-for
  "Nil when `values` are a store and values of the schemas `(f shapes)`
   names, `shapes` being the limits' `:scope` and `:submission`; else the
   invalid-input refusal, or the limits' load fault."
  [f values]
  (anomaly/let-ok [shapes limits/shipped]
    (refusal/invalid (into [:tuple [:fn job-store?]] (f shapes)) values)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-run!
  "Admit `submission` once per scope and idempotency key: `{:job-store/run r
   :job-store/created? b}`. `submission` is `{:submission/scope s
   :submission/idempotency-key k :submission/request-digest d
   :submission/admission a}`: `s` a vector of visible-ASCII strings,
   outermost first, such as a tenant id then a caller id, within the
   configured depth and length; `k` visible ASCII; `a` as `job-run/admit`
   takes it. A replay with the same request digest returns the stored run,
   `created?` false; another digest is an `idempotency-conflict`, and a run
   id another submission holds `run-id-taken`. Optional
   `:submission/request` is a decoded SubmitRequest for the admitted
   workflow, bound to the request digest. The store keeps the winning
   claim's request for internal recovery."
  [store submission]
  (or (refusal-for (juxt :submission) [store (cond-> submission (map? submission) (dissoc :submission/request))])
      (request-refusal submission)
      (protocol/create-run! store submission)))

(defn ^{:stratum 2} admitted-run
  "A committed compatible claim as a create replay. Read without completing an
   interrupted admission. Adapters without this optional lookup return nil."
  [store scope idempotency-key request-digest]
  (or (refusal-for (juxt :scope :idempotency-key (constantly contract/Sha256Hex))
                   [store scope idempotency-key request-digest])
      (when (satisfies? protocol/AdmissionLookup store)
        (protocol/admitted-run store scope idempotency-key request-digest))))

(defn ^{:stratum 2} read-run
  "`{:job-store/run r :job-store/scope s}` for `run-id`, plus
   `:job-store/request` when the winning claim supplied it, or `run-not-found`."
  [store run-id]
  (or (refusal-for (constantly [:uuid]) [store run-id])
      (protocol/read-run store run-id)))

(defn ^{:stratum 2} list-runs
  "The runs whose scope is `scope` or begins with it, oldest first. The
   caller decides who may list a scope: listing a tenant lists every run
   in it."
  [store scope]
  (or (refusal-for (juxt :scope) [store scope])
      (protocol/list-runs store scope)))

(defn ^{:stratum 2} append-event!
  "`{:job-store/run r}` after `event` when the run is still at `revision`;
   else `stale-revision`, or `job-run/transition`'s refusal. An `event`
   that is not a `job-run/Event` is `:invalid-input`, whatever the run's
   state."
  [store run-id revision event]
  (or (refusal-for (constantly [:uuid [:int {:min 0}] job-run/Event]) [store run-id revision event])
      (protocol/append-event! store run-id revision event)))

(defn ^{:stratum 2} run-history
  "`{:job-store/admission a :job-store/events [e]}` for `run-id`, oldest
   first, replayed to the stored run; else `history-broken`."
  [store run-id]
  (or (refusal-for (constantly [:uuid]) [store run-id])
      (protocol/run-history store run-id)))

(defn ^{:stratum 2} uncommitted-events
  "History hashes of events written for `run-id` but never committed."
  [store run-id]
  (or (refusal-for (constantly [:uuid]) [store run-id])
      (protocol/uncommitted-events store run-id)))
