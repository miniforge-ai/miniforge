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
(ns ai.miniforge.agent-environment.controller
  "The controller's state and ports: the ledger store it keeps leases in,
   its clock, the sink every receipt goes to, and the store artifacts
   persist to. A refusal becomes an anomaly only after its receipt is
   emitted. A ledger change returns `{:ledger/before :ledger/after}` or the
   ledger's anomaly, so no caller acts on a change the store did not take."
  (:require
   [ai.miniforge.agent-environment.judge-settings :as judge-settings]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.agent-environment.recovery :as recovery]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} pause
  "The default `:sleep!`: wait `ms` milliseconds; false when interrupted,
   with the thread's interrupt flag set again for its caller."
  [ms]
  ;; Plain try: this component has no slingshot dependency (rule 211).
  (try
    (Thread/sleep (long ms))
    true
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      false)))

(defn ^{:stratum 0} create
  [{:keys [provider clock authorize-recovery? sleep! emit! spans! persist! ledger current-grant claim-ttl-ms judge
           model-grant-directory model-authority-pin verify-model-owner-gone!]
    :or {sleep! pause claim-ttl-ms lease/default-claim-ttl-ms}}]
  (anomaly/let-ok [opened (when model-grant-directory (grant/open-admission-store! model-grant-directory))]
    (if (and opened (not= model-authority-pin (select-keys opened [:store/id :store/backend :store/lock-domain])))
      (refusal/reason-anomaly :anomalies.agent-environment/model-store-unverified {})
      (let [store (when opened (assoc opened :store/verify-owner-gone! verify-model-owner-gone!))]
        (cond-> {:controller/id (random-uuid)
                 :controller/provider provider
                 :controller/authorize-recovery? authorize-recovery?
                 :controller/clock clock
                 :controller/sleep! sleep!
                 :controller/spans! spans!
                 :controller/emit! emit!
                 :controller/persist! persist!
                 :controller/ledger ledger
                 :controller/current-grant (if store (fn [id] (grant/with-model-grant-root! store #(grant/current % id))) current-grant)
                 :controller/model-authority store
                 :controller/claim-ttl-ms claim-ttl-ms
                 :controller/judge (judge-settings/resolved judge)
                 :controller/telemetry-failures (atom {:telemetry/failures 0 :telemetry/last nil})}
          store (assoc :controller/revoke-grant!
                       (fn [id reason now]
                         (grant/with-model-grant-root! store #(grant/revoke-stored! % id reason now)))))))))

(defn ^{:stratum 0} telemetry-failed!
  "Count `failure` in the controller's telemetry failures and keep it as the last one. Returns nil."
  [controller failure]
  (swap! (:controller/telemetry-failures controller)
         #(-> % (update :telemetry/failures inc) (assoc :telemetry/last failure)))
  nil)

(defn ^{:stratum 0} change-entry!
  "Apply `f` to key `k`'s entry by compare-and-set: the ledger's change or anomaly."
  [controller k f]
  (ledger/change! (:controller/ledger controller) k f))

(defn ^{:stratum 0} entry
  [controller k]
  (ledger/entry (:controller/ledger controller) k))

(defn ^{:stratum 0} target
  "The provider target an entry names; before an environment exists, its
   namespace is the one derived from the request."
  [entry]
  (let [request (:entry/request entry)
        environment (:entry/environment entry)
        namespace (or (:environment/namespace environment) (lease/namespace-name request))]
    (cond-> {:target/namespace namespace
             :target/uid (:environment/uid environment)
             :target/generation (:entry/generation entry)}
      (:environment/placement-id request)
      (assoc :target/placement-id (:environment/placement-id request)
             :target/workload-uid (:environment/workload-uid environment))
      (and (:entry/recovery-binding entry) (:environment/workload-uid environment))
      (assoc :target/workload-uid (:environment/workload-uid environment))
      (= :state/provisioning (:entry/state entry))
      (merge (select-keys (get-in entry [:entry/claim :claim/created]) [:target/uid :target/workload-uid])))))

(defn ^{:stratum 0} retain-created!
  "Retain create evidence on this claim without publishing a lease.
   A late receipt may enrich only a matching adopted environment."
  [c request generation created]
  (let [retain (fn [entry]
                 (cond
                   (or (not= request (:entry/request entry))
                       (not= generation (:entry/generation entry))) entry
                   (not= :state/provisioning (:entry/state entry)) (lease/retain-workload-uid entry created)
                   (and (= (:controller/id c) (get-in entry [:entry/claim :claim/controller-id]))
                        (nil? (get-in entry [:entry/claim :claim/created])))
                   (assoc-in entry [:entry/claim :claim/created]
                             (cond-> {:target/uid (:environment/uid created)}
                               (:environment/workload-uid created)
                               (assoc :target/workload-uid (:environment/workload-uid created))))
                   :else entry))]
    (ledger/change! (:controller/ledger c) (lease/request-key request) retain)))

(defn- ^{:stratum 0} claimed
  "The entry a claim leaves: a reservation under `claim` when `request` has
   not expired at `now` and its decision against `existing` then is `:new`,
   else `existing`."
  [request claim grant-id now existing pin]
  (if (and (not (lease/expired? request now))
           (= :new (:decision/kind (lease/acquire-decision existing request now))))
    (recovery/bound (lease/reserve existing request claim grant-id) pin)
    existing))

(defn- ^{:stratum 0} settled
  "Apply `f` only while `lease` is current and the entry is not released:
   a release, once confirmed, is never undone by a late result."
  [lease f existing]
  (if (and (= lease (lease/current-lease existing)) (not= :state/released (:entry/state existing)))
    (f existing)
    existing))

(defn- ^{:stratum 0} reserved-settled
  "Only the original reservation may transition. A late create receipt
   may still identify the workload on a lease adopted by reconciliation."
  [generation outcome existing]
  (cond
    (not= generation (:entry/generation existing)) existing
    (= :state/provisioning (:entry/state existing)) (merge existing outcome)
    (= :state/provisioned (:entry/state outcome)) (lease/retain-workload-uid existing (:entry/environment outcome))
    :else existing))

(defn- ^{:stratum 0} reconciled-from
  "Reconcile `stale` only while it is still the key's exact entry: two
   controllers reconciling at once settle it once."
  [stale environment no-workload? expired? existing]
  (if (= stale existing) (lease/reconciled existing environment no-workload? expired?) existing))

(defn- ^{:stratum 0} decided
  "The acquire decision a claim change made, with the reserved generation
   when `:new`, the environment the decision saw when `:duplicate` (never a
   later entry for the same key), and the stale entry when `:reconcile`;
   refused as `request-expired` when `request` has expired at `now`."
  [request now {:ledger/keys [before after]}]
  (let [decision (if (lease/expired? request now)
                   (lease/decision :refuse :anomalies.agent-environment/request-expired)
                   (lease/acquire-decision before request now))]
    (case (:decision/kind decision)
      :new (assoc decision :decision/generation (:entry/generation after))
      :duplicate (assoc decision :decision/environment (:entry/environment before))
      :reconcile (assoc decision :decision/entry before)
      decision)))

(defn- ^{:stratum 0} failure-reason
  "A provider anomaly's subtype, or its type when it carries none."
  [result]
  (or (anomaly/subtype result) (:anomaly/type result)))

(defn- ^{:stratum 0} withdrawal-steps
  "Only the authority check adds this metadata. Ignore provider anomaly data."
  [result]
  (let [outcome (::withdrawal (meta result))]
    (if (#{:outcome/applied :outcome/uncertain} outcome)
      [(receipt/step :step/namespace-key-withdrawn outcome)]
      [])))

(defn ^{:stratum 0} end-unrecorded
  "`result`, a failed call's, marked so that its receipt says the ledger
   did not record the call's end."
  [result]
  (vary-meta result assoc ::end-unrecorded? true))

(defn- ^{:stratum 0} end-steps
  "The step that explains a later cancel's uncertain drain, for a call the
   ledger may still show in flight; none for any other."
  [result]
  (if (::end-unrecorded? (meta result))
    [(receipt/step :step/call-end-recorded :outcome/uncertain)]
    []))

(defn ^{:stratum 0} claim-for
  [controller now]
  (lease/claim (:controller/id controller)
               (.plusMillis (lease/->instant now) (:controller/claim-ttl-ms controller))))

(defn ^{:stratum 0} record!
  [controller subject operation outcome steps reason]
  (let [at ((:controller/clock controller))
        emitted (receipt/receipt subject operation outcome steps reason at)]
    ((:controller/emit! controller) emitted)
    emitted))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refuse!
  [controller subject operation reason steps]
  (let [refused (record! controller subject operation :outcome/refused steps reason)]
    (refusal/reason-anomaly reason {:receipt/id (:receipt/id refused)})))

(defn ^{:stratum 1} refuse-anomaly!
  "Receipt a refusal, including any key withdrawal, and return it with the receipt id."
  [controller subject operation result]
  (let [refused (record! controller subject operation :outcome/refused (withdrawal-steps result) (anomaly/subtype result))]
    (assoc-in result [:anomaly/data :receipt/id] (:receipt/id refused))))

(defn ^{:stratum 1} finish!
  "Receipt a provider call's `{:call/value :call/steps}` or anomaly and
   return the value or the anomaly. A call whose provider steps ran but
   whose ledger record failed also carries `:call/reason`, so its receipt
   says what applied and why the ledger does not show it. A failed call
   whose end the ledger did not record keeps its outcome and reason, with
   that step last."
  [controller subject operation result]
  (if (anomaly/anomaly? result)
    (let [steps (withdrawal-steps result)
          outcome (if (seq steps) :outcome/refused (refusal/result-outcome result))]
      (record! controller subject operation outcome (concat steps (end-steps result)) (failure-reason result))
      result)
    (let [steps (:call/steps result)]
      (record! controller subject operation (receipt/steps-outcome steps) (concat steps (end-steps result))
               (:call/reason result))
      (:call/value result))))

(defn ^{:stratum 1} claim!
  "Apply `request`'s acquire decision to the ledger by compare-and-set and
   return it, or the ledger's anomaly. An expired request is refused as
   `request-expired` before the ledger is read, and again by any attempt
   that finds it expired: each attempt reads the clock after its read of
   the entry, so a slow read or a lost race cannot reserve or return an
   environment for it, and the decision returned is the one made at the
   time of the attempt that was written.
   A new reservation carries this controller's claim until its TTL ends,
   and `grant-id`, the grant that authorized the acquire."
  [controller request grant-id & [initial?]]
  (let [clock (:controller/clock controller)
        at (volatile! (clock))
        pin (recovery/identity-of (:controller/provider controller))]
    (cond
      (not (recovery/valid? pin)) (lease/decision :refuse :anomalies.agent-environment/preflight-failed)
      (lease/expired? request @at) (lease/decision :refuse :anomalies.agent-environment/request-expired)
      :else
      (anomaly/let-ok [changed (ledger/change! (:controller/ledger controller)
                                               (lease/request-key request)
                                               (fn [existing]
                                                 (let [now (vreset! at (clock))]
                                                   (if (or (and initial? (some? existing)) (not (recovery/matches? pin existing)))
                                                     existing
                                                     (claimed request (claim-for controller now) grant-id now existing pin)))))]
        (cond
          (not (recovery/matches? pin (:ledger/before changed))) (lease/decision :refuse :anomalies.agent-environment/grant-denied)
          (and initial? (some? (:ledger/before changed))) (lease/decision :refuse :anomalies.agent-environment/acquire-in-flight)
          :else (decided request @at changed))))))

(defn ^{:stratum 1} settle!
  "Apply `f` to the entry `lease` names, only while it is still current:
   a stale holder can never move a replacement environment."
  [controller lease f]
  (ledger/change! (:controller/ledger controller) (lease/lease-key lease) (partial settled lease f)))

(defn ^{:stratum 1} settle-reconciled!
  "Settle the stale reservation `stale` with what the provider holds for it."
  [controller stale environment no-workload?]
  (ledger/change! (:controller/ledger controller)
                  (lease/request-key (:entry/request stale))
                  (partial reconciled-from stale environment no-workload?
                           (lease/expired? (:entry/request stale) ((:controller/clock controller))))))

(defn ^{:stratum 1} settle-provision!
  "Record the provision outcome for the generation `claim!` reserved."
  [controller request generation state environment]
  (let [outcome (cond-> {:entry/state state :entry/claim nil :entry/environment environment}
                  (and (:environment/placement-id request) (= :state/released state) (nil? environment))
                  (assoc :entry/no-workload? true))]
    (ledger/change! (:controller/ledger controller)
                    (lease/request-key request)
                    (partial reserved-settled generation outcome))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} finish-model!
  "Keep the effect result if receipt delivery fails after dispatch."
  [controller subject operation result]
  (try
    (finish! controller subject operation result)
    (catch Exception _
      (telemetry-failed! controller :anomalies.agent-environment/model-receipt-undelivered)
      (get result :call/value result))))
