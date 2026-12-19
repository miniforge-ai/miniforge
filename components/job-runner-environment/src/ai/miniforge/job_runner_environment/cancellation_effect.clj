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
(ns ai.miniforge.job-runner-environment.cancellation-effect
  "Fence and settle a retained placement before publishing its receipt."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner-environment.cancellation-binding :as binding]
   [ai.miniforge.job-runner-environment.cancellation-receipt :as receipt]
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]
   [ai.miniforge.worker-model.interface.placement-evidence :as placement-evidence]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pinned-target [environment authority {:placement/keys [acting request lease]}]
  (anomaly/let-ok [pinned (cleanup/pinned-controller environment authority)
                   original (env/placement-lease pinned acting request)]
    (if (= lease original) pinned (binding/stale))))

(defn- ^{:stratum 0} cleaned! [pinned authority {:placement/keys [id acting lease]}]
  (if (and (cleanup/finish! pinned authority acting lease nil id)
           (true? (env/placement-deleted? pinned acting lease)))
    true
    (binding/unavailable)))

(defn- ^{:stratum 0} admit! [{:keys [authority supervised-outcome-fencing?]} id]
  (when (true? supervised-outcome-fencing?)
    (anomaly/let-ok [admitted ((:record-placement-outcome! authority) id :cancelled)]
      (when-not (true? admitted) (binding/stale)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stopped! [pinned authority {:placement/keys [acting lease] :as target}]
  ;; Release is also fenced by the lease and independently verifies deletion.
  (when-not (true? (env/placement-deleted? pinned acting lease))
    (env/cancel! pinned acting lease))
  (cleaned! pinned authority target))

(defn ^{:stratum 1} settled? [{:keys [environment authority supervised-outcome-fencing?]} identity
                               {:placement/keys [id acting lease] :as target}]
  (anomaly/let-ok [handoff (placement-evidence/read-attachment environment id)
                   pinned (pinned-target environment authority target)
                   outcome (when (true? supervised-outcome-fencing?) ((:reconcile-placement-outcome! authority) id))]
    (cond
      (not= target (binding/target-for identity handoff)) (binding/unavailable)
      (and (true? supervised-outcome-fencing?) (not= :cancelled outcome))
      (if (#{:completed :failed} outcome) (binding/not-dispatched) false)
      (and (= :pending (:placement/state handoff))
           (or (= :cancelled outcome) (true? (:placement/closing? handoff))))
      (cleaned! pinned authority target)
      (= :pending (:placement/state handoff)) false
      (and (= :settled (:placement/state handoff)) (true? (:placement/closing? handoff)))
      (anomaly/let-ok [deleted? (env/placement-deleted? pinned acting lease)]
        (if (true? deleted?) true (binding/unavailable)))
      :else (binding/unavailable))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} apply-placement! [{:keys [environment authority receipt-store] :as options} identity handoff]
  (anomaly/let-ok [target (or (binding/target-for identity handoff) (binding/stale))
                   pinned (pinned-target environment authority target)
                   {:ledger/keys [entry] :as row} (receipt/retain! receipt-store identity target)
                   existing (receipt/confirmed-receipt identity entry)]
    (or existing
        (anomaly/let-ok [_ (admit! options (:placement/id target))
                         _ (stopped! pinned authority target)]
          (receipt/publish! receipt-store identity target row)))))

(comment (apply-placement! {} {} {}))
