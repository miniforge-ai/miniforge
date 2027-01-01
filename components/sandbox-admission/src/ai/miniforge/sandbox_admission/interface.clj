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
(ns ai.miniforge.sandbox-admission.interface
  "API surface class 1. Single service owner. Share one Semaphore(Integer/MAX_VALUE) per protected directory.
   Stop admissions and acquire all permits permanently before any maintenance or move."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.account :as account]
   [ai.miniforge.sandbox-admission.binding :as binding]
   [ai.miniforge.sandbox-admission.dispatch :as dispatch]
   [ai.miniforge.sandbox-admission.issuer :as issuer]
   [ai.miniforge.sandbox-admission.authority :as authority]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.lookup :as lookup]
   [ai.miniforge.sandbox-admission.registry :as registry]
   [ai.miniforge.sandbox-admission.reservation :as reservation]
   [ai.miniforge.sandbox-admission.delegation :as delegation]
   [ai.miniforge.sandbox-admission.delegation-schema :as delegated]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid-create?
  ;; The context schema checks the controller. Guard keyword lookups too.
  (let [valid (m/validator [:tuple intent/Context intent/Request])]
    (fn [context request]
      (try
        (and (valid [context request])
             (= :human (get-in context [:principal :principal/kind])))
        (catch ClassCastException _ false)))))

(def ^{:private true :stratum 0} context?
  (let [valid (m/validator intent/Context)]
    (fn [value] (try (valid value) (catch ClassCastException _ false)))))

(defn- ^{:stratum 0} worker-for? [worker id]
  (or (nil? worker)
      (and (intent/plain? worker) (= #{:journal :facts} (set (keys worker)))
           (intent/plain? (:journal worker)) (= :file (:ledger/kind (:journal worker)))
           (intent/plain? (:facts worker)) (= id (:operation (:facts worker))))))

(defn- ^{:stratum 0} with-store! [{:keys [ledger expected gate]} run!]
  (if (and (satisfies? store/LedgerStore ledger) (ledger/durable? ledger)
           (satisfies? store/ConfirmEntry ledger) (= :file (:ledger/kind expected))
           (instance? java.util.concurrent.Semaphore gate))
    (if (.tryAcquire gate)
      (try (anomaly/let-ok [db (ledger/pin-store ledger expected)] (run! db))
           (finally (.release gate)))
      (registry/refusal :unavailable :unavailable))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 0} execution-allocation
  "Derive the exact inputs for reserve! from current verified standalone
   delegation records and a recomputed execution context. Nil refuses.
   Retain the pool and claim for independent settlement."
  [context root child now]
  (when (delegated/valid? [context root child now])
    (delegation/allocation context root child now)))

(defn- ^{:stratum 0} pinned-view! [expected context id db]
  (let [view (lookup/view! db context id)]
    (when (= expected (store/store-identity! db false))
      (if (= :decode (get-in view [:anomaly/data :ledger/operation])) :not-found (or view :not-found)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} restart-page!
  "API surface class 1. Private local service restart only. Pause admissions
   for the full scan. Start with nil, then pass each :after until absent.
   Return published create IDs for one tenant, including terminal work.
   Use only as hints for reconciliation. No read or launch authority."
  [db tenant after limit]
  (if (and (uuid? tenant) (or (nil? after) (uuid? after)) (pos-int? limit))
    (with-store! db #(lookup/restart-page! % tenant after limit))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} provision-input!
  "For the trusted issuer under the live authorization fence. Resolve
   the original environment identifiers and request by operation ID.
   Never return these fields to clients or use them as a grant."
  [db context id]
  (if (and (uuid? id) (context? context) (= :human (get-in context [:principal :principal/kind])))
    (with-store! db #(lookup/provision-input! % context id))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} review-input!
  "API surface class 1. Trusted worker only. While holding the service lock,
   capture the immutable create and a predicate that reruns every permission
   with a fresh checker for the same session. The issuer must independently
   confirm the stored record before dispatch. Never serialize this result."
  [db context id]
  (if (and (uuid? id) (context? context) (= :human (get-in context [:principal :principal/kind])))
    (with-store! db #(lookup/review-input! % context id))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} create-view!
  "Confirm current read access and return the original admission time when
   available. Missing and denied operations share a refusal."
  [db context id]
  (if (and (uuid? id) (context? context))
    (let [result (with-store! db (partial pinned-view! (:expected db) context id))]
      (if (or (= :not-found result) (= id (:operation-id result))) result :unavailable))
    :not-found))

(defn ^{:stratum 1} check-execution!
  "Confirm the same live reservation at handoff. Hold the authority and
   settlement fence throughout. Recheck relations, policy, lease and
   dispatch ownership separately. Only :held proves a reservation."
  [db context root child clock]
  (if-let [allocation (when (fn? clock) (execution-allocation context root child (clock)))]
    (with-store! db
      (fn [pinned]
        (anomaly/let-ok [result (reservation/held! pinned allocation)]
          (let [now (clock)]
            (if (and (instance? java.time.Instant now) (delegation/current? child now))
              result
              (registry/refusal :unauthorized :refused))))))
    (registry/refusal :unauthorized :refused)))

(defn- ^{:stratum 1} change-reservation! [db basis request finish?]
  (if (and (account/valid? [basis request])
           (account/matches-pool? basis request) (not= (:grant request) (:root basis)))
    (with-store! db #(reservation/change! % basis request finish?))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} create-observation!
  "For the trusted audit writer. Confirm the exact request and return its
   immutable :facts and separate :requested-at under one current read fence.
   An older record may lack a timestamp. No result permits launch."
  [db context request id]
  (if (and (uuid? id) (valid-create? context request))
    (with-store! db #(lookup/facts! % context request id))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} record-create!
  "Create with the session, policy, authoritative objects and [:targets :plan] pin.
   Replay needs current read access. The operation ID confers no authority."
  [db context request]
  (if (valid-create? context request)
    (with-store! db #(registry/record-create! % context request))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} delivery-binding!
  "Under the local authority fence supply the same current context and
   revalidated plan as at dispatch. Confirm a completed standalone create
   and its current provision grant. Return the original ticket, grant ID
   and recorded lease for internal comparison only. No new grant, launch
   or data permission. Verify the live lease and authorize each handoff."
  [ports live]
  (if (authority/valid? [ports live])
    (with-store! ports
      (fn [db]
        (anomaly/let-ok [result (binding/lookup! (assoc ports :ledger db) live)]
          (if (= (:expected ports) (store/store-identity! db false))
            result
            (registry/refusal :unavailable :unavailable)))))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} prepare-provision!
  "Trusted standalone issuer only. No workflow or delegated requests.
   Supply current policy, plan and session. Bind the worker journal
   and facts at first preparation. Retries cannot switch dispatch mode."
  ([ports live] (prepare-provision! ports live nil))
  ([ports live worker]
   (if (and (authority/valid? [ports live]) (worker-for? worker (:operation-id live)))
     (with-store! ports #(issuer/prepare! (assoc ports :ledger % :worker worker) live))
     (registry/refusal :invalid-input :invalid))))

(defn ^{:stratum 1} commit-provision!
  "Commit one prepared operation. Trusted inspect! must hold current service
   authority stable through its callback. For a journal worker also supply
   its pinned journal identity and confirmed admission facts, with a separate
   final! inspection under that fence after claim. start! launches synchronously,
   returning an owned handle or nil only on definite non-submission.
   observe! must return the exact lease, correlation and target. Missing or
   mismatched evidence requires reconciliation."
  ([ports prepared inspect! start! observe!]
   (commit-provision! ports prepared nil inspect! inspect! start! observe!))
  ([ports prepared worker inspect! final! start! observe!]
   (if (and (m/validate [:tuple authority/Ports authority/Prepared fn? fn? fn? fn?]
                        [ports prepared inspect! final! start! observe!])
            (worker-for? worker (:operation-id prepared)))
     (with-store! ports #(dispatch/commit! (assoc ports :ledger %) (assoc prepared :worker worker) inspect! final! start! observe!))
     (registry/refusal :invalid-input :invalid))))

(defn ^{:stratum 1} recover-worker!
  "Reopen protected worker facts without user read authority. Under operation
   ownership reconfirm that exact marker, grant and journal before probing.
   Include the original principal as :owner on a confirmed acquisition.
   Keep these facts private to the controller."
  [ports locator journal before? probe!]
  (if (m/validate [:tuple authority/Ports authority/Locator :map fn? fn?] [ports locator journal before? probe!])
    (with-store! ports
      (fn [db]
        (let [id (:operation-id locator)
              marker (:ledger/entry (registry/confirmed-read! db [:sandbox/worker id]))
              {:keys [facts grant-id]} marker]
          (when (and (= journal (:journal marker)) (uuid? grant-id) (= id (:operation facts))
                     (= (:tenant locator) (:tenant facts)))
            (let [bound (assoc locator :worker (dissoc marker :grant-id) :before? (partial before? facts))
                  result (dispatch/recover! (assoc ports :ledger db) bound (partial probe! grant-id))]
              (when (= id (:operation-id result)) (assoc result :facts facts)))))))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} recover-acquisition!
  "Trusted controller recovery only. Supply the protected tenant, operation
   and configured provider target. Use an independent read-only probe.
   Never expose the receipt to a client or infer present access from it."
  [ports locator probe!]
  (if (m/validate [:tuple authority/Ports authority/Locator fn?] [ports locator probe!])
    (with-store! ports #(dispatch/recover! (assoc ports :ledger %) locator probe!))
    (registry/refusal :invalid-input :invalid)))

(defn ^{:stratum 1} reconcile-provision!
  "Ask a trusted independent observer for the original acquisition after a lost
   response. Only observed creation can resolve the effect. Missing evidence
   never permits another dispatch. This result confers no execution authority."
  [ports prepared probe!]
  (if (m/validate [:tuple authority/Ports authority/Prepared fn?] [ports prepared probe!])
    (with-store! ports #(dispatch/reconcile! (assoc ports :ledger %) prepared probe!))
    (registry/refusal :invalid-input :invalid)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-facts!
  "Return just the confirmed facts for position one or an anomaly."
  [db context request id]
  (anomaly/let-ok [view (create-observation! db context request id)] (:facts view)))

(defn ^{:stratum 2} readable-create?
  "Recheck operation read access for the current authenticated principal.
   Hold the scope fence through delivery. Authorize event contents separately."
  [db context id]
  (map? (create-view! db context id)))

(defn ^{:stratum 2} reserve!
  "Charge an authenticated allocation against the immutable root. No result authorizes dispatch."
  [db basis request]
  (change-reservation! db basis request false))

(defn ^{:stratum 2} settle!
  "Release only slots after independently confirmed termination. Keep count and spend charged."
  [db basis request]
  (change-reservation! db basis request true))

(defn ^{:stratum 2} accept-create!
  "Record the request and confirm its lookup before returning the ID.
   Hold authority stable and retry with the same intent after uncertainty.
   This establishes neither an audit record nor permission to launch."
  [db context request]
  (anomaly/let-ok [result (record-create! db context request)]
    (with-store! db #(lookup/publish! % context request result))))

(comment (record-create! nil {} {}))
