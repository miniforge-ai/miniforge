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
(ns ai.miniforge.worker-model.interface
  "API surface class 1. A trusted service dispatches a prepared native Codex model call."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.control-ledger :as control-ledger]
   [ai.miniforge.worker-model.core :as core]
   [ai.miniforge.worker-model.hosted :as hosted]
   [ai.miniforge.worker-model.hosted-context :as context]
   [ai.miniforge.worker-model.hosted-workload :as workload]
   [ai.miniforge.worker-model.hosted-placement :as placement]
   [ai.miniforge.worker-model.hosted-placement-index :as placement-index]
   [ai.miniforge.worker-model.hosted-successor :as successor]
   [ai.miniforge.worker-model.hosted-successor-restore :as successor-restore]
   [ai.miniforge.worker-model.placement-ledger :as placement-ledger]
   [ai.miniforge.worker-model.placement-admission :as admission]
   [ai.miniforge.worker-model.lease-authority :as lease-authority]
   [ai.miniforge.worker-model.readiness-settings :as readiness]
   [ai.miniforge.worker-model.workload-credential :as credential]
   [ai.miniforge.worker-model.schema :as schema]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Profile "Pinned model, destination, policy revision and input limit." schema/profile)

(def ^{:stratum 0} ReadinessWaitMs
  "How long, in milliseconds, a caller may let the readiness probe take."
  schema/readiness-wait-ms)

(def ^{:stratum 0} Ports "Trusted authority, effect-store and provider ports." schema/ports)

(def ^{:stratum 0} proposal
  "Build the exact spend proposal for a trusted profile, authenticated worker and input.
   The proposal retains the input digest. Prepare and sign it before calling invoke!.
   The spend grant must be bound to the exact effect ID."
  binding/proposal)

(def ^{:stratum 0} invoke!
  "Invoke an existing signed spend effect using the runtime's pinned profile.
   authenticate! receives credentials and effect ID. It establishes the audience-bound
   worker and loads the invocation grant ID independently from trusted state.
   That grant is separate from the one used to admit the worker session.
   current-lease! returns the live lease and expiry from the trusted controller.
   Hosted calls use admit! to claim the lease and control-plane revisions
   before the effect store claims the provider attempt.
   authorize! must affirm live policy, data eligibility and destination for the
   exact proposal and input at dispatch. generate! is the trusted provider adapter.
   Only confirmed text results are returned as text. Durable outcomes retain the
   provider reference and give a retry the original effect identity. The text-only
   adapter has no cost or token ceiling enforcement and refuses either ceiling."
  core/invoke!)

(def ^{:stratum 0} hosted-scope
  "Exact approval scope from the binding, pinned model profile and normalized input."
  context/scope)

(def ^{:stratum 0} hosted-approval-digest
  "Digest to sign as :envelope/model-approval-sha256."
  context/approval-digest)

(def ^{:stratum 0} hosted-policy-key
  "The trusted tenant-control ledger key. Publish policy and exact signed
   approvals together as {:policy policy :approvals {effect-id evidence}}."
  context/policy-key)

(def ^{:stratum 0} hosted-launch-key
  "Key for the host-owned admitted launch record, with :launch/state,
   :launch/binding and :launch/profile."
  workload/launch-key)

(defn- ^{:stratum 0} placement-port [owner storage open! f]
  (fn [& args]
    (anomaly/let-ok [ledger (or @storage
                                (locking storage
                                  (or @storage
                                      (anomaly/let-ok [opened (open!)]
                                        (reset! storage opened)))))]
      (when ledger
        (apply f {:authority-ledger ledger :authority-store owner} args)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} composed-authority
  "The ports of `hosted-authority`, or nil when the options do not fit together."
  [{:keys [environment effect-directory generate! readiness-wait-ms] :as options}]
  (let [owner (env/model-authority-store environment)
        clock (env/model-clock environment)
        spend-dir (grant/model-effect-directory owner)
        current! (fn [id] (grant/with-model-store! owner #(grant/current % id)))
        authority-ledger (when owner (grant/with-model-store! owner (fn [_] (control-ledger/open owner))))
        placements (atom nil)
        open-placement! #(placement-ledger/open owner authority-ledger)
        bound (assoc (dissoc options :grant-directory) :clock clock :effect-directory spend-dir
                     :authority-store owner :current-grant! current! :authority-ledger authority-ledger
                     :placement-admissible? (placement-port owner placements open-placement! admission/worker-admissible?))]
    (when (and (some? (:store/backend owner))
               (or (nil? effect-directory) (= effect-directory spend-dir))
               (m/validate hosted/Options bound))
      {:record-launch! (partial workload/record-launch! bound)
       :launch-matches? (partial workload/launch-matches? bound)
       :launch-recorded? (partial workload/launch-recorded? bound)
       :reconcile-launch! (partial workload/reconcile-launch! bound)
       :issue-credential! (partial workload/issue! bound)
       :placement-ready? (placement-ledger/bounded-probe
                          (fn []
                            (grant/with-model-store! owner
                              (fn [_]
                                (anomaly/let-ok [root (store/probe-write! authority-ledger [:worker-model/root-write-probe])]
                                  (if (true? root)
                                    (let [lease (lease-authority/ready! owner authority-ledger environment)]
                                      (if (true? lease)
                                        ((placement-port owner placements open-placement!
                                                         (fn [{:keys [authority-ledger]}]
                                                           (store/probe-write! authority-ledger [:worker-model/placement-probe]))))
                                        lease))
                                    root)))))
                          readiness-wait-ms)
       :lease-store-pin! (partial lease-authority/pin authority-ledger)
       :begin-placement! (placement-port owner placements open-placement! placement/begin!)
       :record-placement-lease! (placement-port owner placements open-placement! placement/record-lease!)
       :issue-placement-credential! (fn [id acting binding profile]
                                      (workload/issue! (assoc bound :placement-id id :placement-lock-id (admission/lock-id id)) acting binding profile
                                                       (fn [digest] ((placement-port owner placements open-placement! placement/reserve-credential!) id acting binding digest false))))
       :issue-turn-credential! (fn [id acting binding profile]
                                 (anomaly/let-ok [pinned (lease-authority/environment-for bound {:credential/placement-id id})]
                                   (workload/issue! (assoc bound :environment pinned :placement-id id :placement-lock-id (admission/lock-id id)) acting binding profile
                                                    (fn [digest] ((placement-port owner placements open-placement! placement/reserve-credential!) id acting binding digest true)))))
       :renew-placement-credential! (fn [id acting binding profile digest]
                                      (workload/renew! (assoc bound :placement-lock-id (admission/lock-id id)) id acting binding profile digest
                                                       (partial (placement-port owner placements open-placement! placement/retained-credential?) id binding)))
       :renew-active-placement-credential! (fn [id acting binding profile]
                                             (let [active! (partial (placement-port owner placements open-placement! placement/active-worker-credential) id binding)
                                                   retained? (partial (placement-port owner placements open-placement! placement/retained-credential?) id binding)]
                                               (anomaly/let-ok [digest (active!)]
                                                 (workload/renew! (assoc bound :placement-lock-id (admission/lock-id id)) id acting binding profile digest
                                                                  (fn [candidate]
                                                                    (anomaly/let-ok [active (active!)]
                                                                      (when (= candidate active) (retained? candidate))))))))
       :with-worker-record! (placement-port owner placements open-placement! placement/with-worker-record!)
       :close-placement! (placement-port owner placements open-placement! placement/close!)
       :finish-placement! (placement-port owner placements open-placement! placement/finish!)
       :pending-placements (placement-port owner placements open-placement! placement/pending)
       :begin-supervised-placement! (placement-port owner placements open-placement! placement-index/begin!)
       :supervised-placement! (placement-port owner placements open-placement! placement-index/lookup!)
       :continuation-source! (placement-port owner placements open-placement!
                                              (fn [placement-options id]
                                                (successor/continuation-source! placement-options authority-ledger environment id)))
       :reserve-successor! (placement-port owner placements open-placement!
                                           (fn [placement-options & args]
                                             (apply successor/reserve! placement-options authority-ledger environment args)))
       :successor-placement! (placement-port owner placements open-placement!
                                             (fn [placement-options id]
                                               (successor/lookup! placement-options authority-ledger environment id)))
       :restore-successor! (placement-port owner placements open-placement!
                                           (fn [placement-options & args]
                                             (apply successor-restore/ensure! placement-options authority-ledger args)))
       :reconcile-placement-outcome! (placement-port owner placements open-placement! placement/reconcile-outcome!)
       :record-placement-outcome! (placement-port owner placements open-placement! placement/record-outcome!)
       :revoke-credential! (partial credential/revoke! bound)
       :prepare! (partial hosted/prepare! bound)
       :reconcile! (partial effect/reconcile-owned! owner)
       :write-controls! (partial hosted/write-controls! bound)
       :ports {:effect-directory spend-dir :clock clock :generate! generate!
               :authenticate! (partial hosted/authenticate! bound)
               :admit! (partial hosted/admit! bound)
               :current-grant! current!
               :current-lease! (constantly nil)
               :authorize! (constantly false)}})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} hosted-authority
  "Compose the hosted gateway with its environment controller and provider.
   The controller supplies the clock and verified shared storage for grants,
   effects, hosted credentials, launches and tenant policy.
   Each tenant policy names the current revision and allowed labels keyed by
   [destination model]. Each approval record carries a scope, label set,
   retained grant ID and runtime-signed envelope. Publish policy and approval
   updates through :write-controls! with the tenant and expected revision.
   :begin-placement! retains a cleanup intent before acquisition; the
   placement lease and credential ports attach immutable observations.
   :pending-placements lists outstanding handoffs for a trusted supervisor,
   which calls :finish-placement! after verified withdrawal and release.
   :begin-supervised-placement! retains a run/attempt index before creating
   its placement intent. :supervised-placement! looks up that exact index,
   including retained settled outcomes. :continuation-source! reads independent
   acceptance for a failed, settled, deleted source. :reserve-successor! retains
   the same-source successor intent and :successor-placement! resolves that link.
   :restore-successor! acknowledges exact material restoration before launch. :reconcile-placement-outcome!
   confirms an interrupted matching outcome publication.
   :placement-ready? waits at most :readiness-wait-ms for the ledgers to take a
   write, 1 to 60000. The default is in config/worker-model/readiness.edn.
   Returns nil when the options do not fit together, and an anomaly saying why
   when that file cannot be read or its settings are not valid."
  [options]
  (anomaly/let-ok [{:readiness/keys [wait-ms]} @readiness/defaults]
    (composed-authority (merge {:readiness-wait-ms wait-ms} options))))

(comment ::trusted-model-invocation)
