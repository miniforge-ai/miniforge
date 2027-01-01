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
(ns ai.miniforge.agent-environment.lifecycle
  "Every provider is driven through this sequence: admit, preflight, claim
   the ledger, provision, then lease-checked calls until release. Each call
   emits one receipt; a failed provision also emits its cleanup receipt."
  (:require
   [ai.miniforge.agent-environment.admission :as admission]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.lifecycle.cancellation :as cancellation]
   [ai.miniforge.agent-environment.lifecycle.cleanup :as cleanup]
   [ai.miniforge.agent-environment.lifecycle.grant-check :as grant-check]
   [ai.miniforge.agent-environment.lifecycle.judge :as judge]
   [ai.miniforge.agent-environment.lifecycle.model-observation :as model-observation]
   [ai.miniforge.agent-environment.lifecycle.provisioning :as provisioning]
   [ai.miniforge.agent-environment.lifecycle.reconcile :as reconcile]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} duplicate
  "The environment the claim decision saw; re-reading the ledger could
   return a later generation of the same key."
  [c acting request decision]
  (let [env (:decision/environment decision)]
    (controller/record! c (support/subject-of acting request env) :environment/acquire :outcome/duplicate [] nil)
    env))

(defn- ^{:stratum 0} observed
  [c lease target & [deadline]]
  (let [provider (support/provider c)
        seen (if deadline (model-observation/observe provider target (support/now c) deadline)
                 (protocol/observe provider target))]
    (cond
      (anomaly/anomaly? seen) (support/as-call seen)
      (not= (:lease/environment-uid lease) (:observed/uid seen))
      (refusal/reason-anomaly :anomalies.agent-environment/uid-mismatch {:observed/uid (:observed/uid seen)})
      (and deadline (not= (:lease/generation lease) (:observed/generation seen)))
      (refusal/reason-anomaly :anomalies.agent-environment/stale-lease {:observed/generation (:observed/generation seen)})
      :else (support/as-call {:readiness/ready? (:observed/ready? seen)}))))

(defn- ^{:stratum 0} persisted
  "Persist every path, then record each reference the store accepted on the
   entry. The receipt has one step per path; the caller gets the references
   or the first failure, or the ledger's anomaly when it did not record the
   accepted ones. When any path's failure may still run, so may the call."
  [c lease target paths]
  (let [stored (mapv #(support/persist-one c lease target %) paths)
        accepted (filterv (complement anomaly/anomaly?) stored)
        value (or (first (filter anomaly/anomaly? stored)) stored)
        steps (mapv support/artifact-step stored)
        unseen? (some support/may-still-run? stored)]
    (cond-> (support/recorded-call (support/accepted! c lease accepted) value steps)
      unseen? (assoc :call/may-still-run? true))))

(defn- ^{:stratum 0} recorded-artifacts
  "The references `acting` stored, from a fresh read checked again: after
   `leased`'s checks a rival may release the entry and another principal
   take its key."
  [c acting lease _target]
  (let [{:keys [entry refusal]} (support/entry-check c :environment/artifacts acting lease)]
    (cond
      (anomaly/anomaly? refusal) refusal
      refusal (refusal/reason-anomaly refusal {})
      :else (support/as-call (get-in entry (lease/artifacts-path entry) [])))))

(defn- ^{:stratum 0} provisioned
  "Provision the reserved `generation` only while this controller still
   holds it and the retained grant still admits the request. The claim
   exists before the fresh grant read, so a concurrent revocation either
   denies this call or can see the in-flight claim in the ledger."
  [c acting subject request generation staged?]
  (let [entry (controller/entry c (lease/request-key request))
        refused (when-not (anomaly/anomaly? entry)
                  (support/grant-record-refusal c (:entry/grant-id entry) acting request))]
    (cond
      (anomaly/anomaly? entry) (controller/refuse-anomaly! c subject :environment/acquire entry)
      (not (lease/claim-held? entry (:controller/id c) generation (support/now c))) (controller/refuse! c subject :environment/acquire :anomalies.agent-environment/claim-lost [])
      refused (provisioning/refuse-before-dispatch! c subject request generation refused)
      staged? (provisioning/provision c acting request generation true)
      :else (provisioning/provision c acting request generation))))

(defn- ^{:stratum 0} once
  "A decision reached after reconciling: a second reconcile is refused with
   the entry's state reason, so an acquire reconciles at most once."
  [decision]
  (if (= :reconcile (:decision/kind decision))
    (lease/decision :refuse (get lease/state->refusal (get-in decision [:decision/entry :entry/state])
                                 :anomalies.agent-environment/acquire-in-flight))
    decision))

(defn ^{:stratum 0} preflight
  [c acting request]
  (let [subject (receipt/request-subject acting request)
        failures (if-let [refused (admission/identity-refusal acting request)]
                   [refused]
                   (support/preflight-failures c request))
        outcome (if (seq failures) :outcome/refused :outcome/applied)
        reason (when (seq failures) :anomalies.agent-environment/preflight-failed)]
    (controller/record! c subject :environment/preflight outcome (mapv support/failure-step failures) reason)
    {:preflight/failures failures}))

(defn- ^{:stratum 0} admission-check
  "The entry check, then for exec, copy, export and judge the live grant, then the
   call's admission recorded in the ledger: the grant lookup can block, and a
   cancel or release that lands meanwhile must refuse the call."
  [c operation acting lease model-info]
  (let [checked (support/entry-check c operation acting lease)
        authority (when-not (:refusal checked) (grant-check/authority-refusal c operation acting (:entry checked)))]
    (cond
      (:refusal checked) checked
      authority (assoc checked :refusal authority)
      (contains? admission/operation-effects operation)
      (if model-info (support/admitted! c operation acting lease model-info) (support/admitted! c operation acting lease))
      :else checked)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} model-deadline [c acting lease target grant-id admission-id current ceiling]
  (when (= grant-id (:grant/id current))
    (anomaly/let-ok [signed? (grant/check-signature current)
                     live (when signed? (support/entry-check c :environment/model-dispatch acting lease))
                     refused (:refusal live)]
      (when-let [request (when-not refused (get-in live [:entry :entry/request]))]
        (let [observed-until (.plusMillis ^Instant (support/now c) model-observation/max-observe-ms)
              ^Instant deadline (first (sort (map lease/->instant
                                                  [(:grant/expires-at current) (:environment/expires-at request)
                                                   ceiling observed-until])))
              ready! #(anomaly/let-ok [seen (observed c lease target deadline)]
                        (if (get-in seen [:call/value :readiness/ready?])
                          true
                          (refusal/reason-anomaly :anomalies.agent-environment/environment-not-ready {})))]
          (anomaly/let-ok [_ (ready!)
                           checking (support/advance-model-claim! c acting lease admission-id nil :checking)
                           confirmed (when checking (ready!))
                           authorized (when confirmed (support/advance-model-claim! c acting lease admission-id :checking :authorized))]
            (let [now (support/now c)]
              (when (and authorized (.isAfter deadline now)
                         (nil? (admission/grant-refusal :effect/provision current acting request now)))
                deadline))))))))

(defn- ^{:stratum 1} acquisition
  "Act on a claim decision: provision the new generation, return the
   duplicate, or refuse. A `:reconcile` decision settles the stale
   reservation first and acts on the fresh decision."
  [c acting subject request grant-id decision staged?]
  (cond
    (anomaly/anomaly? decision) (controller/refuse-anomaly! c subject :environment/acquire decision)
    (= :new (:decision/kind decision)) (provisioned c acting subject request (:decision/generation decision) staged?)
    (= :duplicate (:decision/kind decision)) (duplicate c acting request decision)
    (= :reconcile (:decision/kind decision)) (acquisition c acting subject request grant-id
                                                          (once (reconcile/reconcile! c acting request grant-id decision)) false)
    :else (controller/refuse! c subject :environment/acquire (:decision/reason decision) [])))

(defn- ^{:stratum 1} leased
  "Run `call` on the leased environment only after every check, each read
   from the ledger, never from what the caller holds: the acting tenant,
   the lease and the entry's state, the principal that acquired it, and
   for exec, copy, export and judge the grant that authorized it, as it stands
   now, and the call's admission, cleared once the provider answers. A
   refused call never runs. A denied grant on a keyed entry triggers only
   key withdrawal. A call that throws is `answered`'s anomaly,
   settled and receipted as any failure. A grant lookup that threw during
   the call, between provider calls, is thrown on after the receipt, with
   anything settling threw attached as suppressed. The
   call settles and is receipted `uninterruptible`: a durable ledger's
   file channel closes on an interrupt, even one this thread already
   consumed, and the call's end would then go unrecorded. An interrupt the call returned with, from a
   provider's answer or a pause cut short, or one that lands meanwhile, is
   set again after. `settled` runs after the receipt, on the same thread,
   its value ignored: telemetry that never delays or fails the receipt."
  [c operation acting lease call & [settled model-info with-entry?]]
  (let [subject (cond-> (receipt/lease-subject acting lease)
                  model-info (assoc :receipt/effect-id (:admission/model-effect-id model-info)))
        forged (admission/tenant-refusal acting (:lease/tenant-id lease))
        {:keys [entry refusal admission]} (when-not forged (admission-check c operation acting lease model-info))]
    (cond
      forged (controller/refuse! c subject operation forged [])
      (anomaly/anomaly? refusal) (support/uninterruptible #(controller/refuse-anomaly! c subject operation refusal))
      refusal (controller/refuse! c subject operation refusal [])
      :else (let [run! (if (or model-info with-entry?) #(call % entry admission) call)
                  result (support/answered run! (controller/target entry))
                  finish! (if model-info controller/finish-model! controller/finish!)
                  settle #(let [finished (finish! c subject operation (support/cleared! c lease admission result))]
                            (when settled (settled))
                            finished)]
              (grant-check/rethrown-after! result #(support/uninterruptible settle))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} acquire!
  [c acting grant request & [staged?]]
  (let [subject (receipt/request-subject acting request)
        at (support/now c)
        grant-id (:grant/id grant)
        refused (or (admission/identity-refusal acting request)
                    (when (and staged?
                               (or (not (satisfies? protocol/StagedProvision (support/provider c)))
                                   (not= :isolation/shared-kernel (:environment/isolation request))
                                   (contains? request :environment/namespace-key?)
                                   (contains? request :environment/placement-id)))
                      :anomalies.agent-environment/preflight-failed)
                    (admission/expiry-refusal request at)
                    (support/grant-record-refusal c grant-id acting request))
        failures (when-not refused (support/preflight-failures c request))
        decision (when-not (or refused (seq failures)) (controller/claim! c request grant-id staged?))]
    (cond
      (anomaly/anomaly? refused) (assoc-in (controller/refuse-anomaly! c subject :environment/acquire refused)
                                           [:anomaly/data :environment/pre-reservation?] true)
      refused (assoc-in (controller/refuse! c subject :environment/acquire refused [])
                        [:anomaly/data :environment/pre-reservation?] true)
      (seq failures) (assoc-in (controller/refuse! c subject :environment/acquire
                                                   :anomalies.agent-environment/preflight-failed
                                                   (mapv support/failure-step failures))
                               [:anomaly/data :environment/pre-reservation?] true)
      :else (acquisition c acting subject request grant-id decision staged?))))

(defn ^{:stratum 2} readiness
  [c acting lease & [hosted?]]
  (leased c :environment/readiness acting lease
          #(let [deadline (when hosted?
                            (.plusMillis ^Instant (support/now c) model-observation/max-observe-ms))]
             (observed c lease % deadline))))

(defn ^{:stratum 2} model-dispatch!
  [c acting lease effect-id dispatch!]
  (let [store (:controller/model-authority c)
        run! (fn [backend target entry admitted]
               (let [deadline (lease/->instant (get-in entry [:entry/request :environment/expires-at]))]
                 (anomaly/let-ok [ready (observed c lease target deadline)]
                   (if (get-in ready [:call/value :readiness/ready?])
                     (let [id (:entry/grant-id entry)]
                       (dispatch! id (partial model-deadline c acting lease target id (:admission/id admitted))
                                  backend (partial grant/model-owner-current? store effect-id backend)))
                     (refusal/reason-anomaly :anomalies.agent-environment/environment-not-ready {})))))
        admission {:admission/model-effect-id effect-id :admission/model-store-id (:store/id store)}]
    (grant/with-model-owner! store effect-id true
      (fn [backend]
        (leased c :environment/model-dispatch acting lease (partial run! backend) nil
                (assoc admission :admission/model-backend backend))))))

(defn ^{:stratum 2} exec!
  [c acting lease command]
  (leased c :environment/exec acting lease #(support/as-call (protocol/exec! (support/provider c) % command))))

(defn ^{:stratum 2} exec-on-workload! [c acting lease command uid until]
  (let [provider (support/provider c)
        run! (fn [target entry _]
               (let [original (get-in entry [:entry/environment :environment/workload-uid])
                     expires (lease/->instant (get-in entry [:entry/request :environment/expires-at]))
                     deadline (first (sort [expires until]))]
                 (if (and (= uid original) (satisfies? protocol/WorkloadInput provider)
                          (.isBefore ^Instant (support/now c) deadline))
                   (support/as-call
                    (protocol/exec-on-workload! provider (assoc target :target/workload-uid original) command deadline))
                   (refusal/reason-anomaly :anomalies.agent-environment/environment-not-ready {}))))]
    (leased c :environment/exec acting lease run! nil nil true)))

(defn ^{:stratum 2} write-file!
  [c acting lease path text]
  (leased c :environment/copy acting lease
          #(support/as-call (protocol/write-file! (support/provider c) % path text))))

(defn ^{:stratum 2} read-file
  [c acting lease path]
  (leased c :environment/copy acting lease #(support/as-call (protocol/read-file (support/provider c) % path))))

(defn ^{:stratum 2} persist-artifacts!
  [c acting lease paths]
  (leased c :environment/persist-artifacts acting lease #(persisted c lease % paths)))

(defn ^{:stratum 2} artifacts
  [c acting lease]
  (leased c :environment/artifacts acting lease (partial recorded-artifacts c acting lease)))

(defn ^{:stratum 2} judge!
  "A provider without the readiness port is refused before any ledger change."
  [c acting lease declaration exit-code]
  (if (satisfies? protocol/ReadinessProvider (support/provider c))
    (let [telemetry (volatile! nil)]
      (leased c :environment/judge acting lease #(judge/judged c acting lease % declaration exit-code telemetry)
              #(judge/spans-sent! c @telemetry)))
    (controller/refuse! c (receipt/lease-subject acting lease) :environment/judge
                        :anomalies.agent-environment/readiness-unsupported [])))

(defn ^{:stratum 2} cancel!
  [c acting lease]
  (leased c :environment/cancel acting lease (fn [_] (cancellation/stop! c lease false))))

(defn ^{:stratum 2} release!
  ([c acting lease] (release! c acting lease (constantly true)))
  ([c acting lease permitted?]
   (let [entry (when (:controller/model-authority c) (controller/entry c (lease/lease-key lease)))
         prior (:entry/cleanup entry)
         operation :environment/release]
     (if (or (lease/released-placement? entry acting lease)
             (and (= :state/released (:entry/state entry))
                  (= lease (lease/current-lease entry))
                  (nil? (admission/tenant-refusal acting (:lease/tenant-id lease)))
                  (nil? (admission/principal-refusal acting (:entry/request entry)))
                  (:cleanup/applied? prior) (:cleanup/verified? prior)))
       (let [result {:call/outcome :outcome/applied}]
         (controller/finish! c (receipt/lease-subject acting lease) operation
                             {:call/value result :call/steps [(receipt/step :step/verified :outcome/applied)]}))
       (leased c operation acting lease #(cleanup/released! c lease % permitted?))))))
