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
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pinned-target [environment authority {:placement/keys [acting request lease]}]
  (anomaly/let-ok [pinned (cleanup/pinned-controller environment authority)
                   original (env/placement-lease pinned acting request)]
    (if (= lease original) pinned (binding/stale))))

(defn- ^{:stratum 0} stopped! [pinned authority {:placement/keys [id acting lease]}]
  ;; Release is also fenced by the lease and independently verifies deletion.
  (when-not (true? (env/placement-deleted? pinned acting lease))
    (env/cancel! pinned acting lease))
  (if (and (cleanup/finish! pinned authority acting lease nil id)
           (true? (env/placement-deleted? pinned acting lease)))
    true
    (binding/unavailable)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settled? [{:keys [environment authority]} {:control/keys [run-id attempt] :as identity}
                               {:placement/keys [id acting lease] :as target}]
  (anomaly/let-ok [rows ((:placements-for-run authority) run-id attempt)
                   pinned (pinned-target environment authority target)]
    (let [handoff (some #(when (= id (:placement/id %)) %) rows)]
      (cond
        (not= target (binding/target-for identity handoff)) (binding/unavailable)
        (seq (disj (:placement/unresolved handoff) :outcome)) (binding/unavailable)
        (= :pending (:placement/state handoff)) false
        (and (= :settled (:placement/state handoff)) (true? (:placement/closing? handoff)))
        (anomaly/let-ok [deleted? (env/placement-deleted? pinned acting lease)]
          (if (true? deleted?) true (binding/unavailable)))
        :else (binding/unavailable)))))

(defn ^{:stratum 1} apply-placement! [{:keys [environment authority receipt-store]} identity handoff]
  (anomaly/let-ok [target (or (binding/target-for identity handoff) (binding/stale))
                   pinned (pinned-target environment authority target)
                   {:ledger/keys [entry] :as row} (receipt/retain! receipt-store identity target)
                   existing (receipt/confirmed-receipt identity entry)]
    (or existing
        (anomaly/let-ok [_ (stopped! pinned authority target)]
          (receipt/publish! receipt-store identity target row)))))

(comment (apply-placement! {} {} {}))
