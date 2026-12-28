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
   [ai.miniforge.worker-model.interface.cancellation-fence :as fence]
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

(defn ^{:stratum 0} fenced-target! [{:keys [environment successor-fencing?]} identity]
  (anomaly/let-ok [handoff ((if (true? successor-fencing?) fence/read-fence! fence/read-root-fence!) environment (binding/stop-root identity))]
    (when handoff
      (or (when (:placement/stop-fence handoff) (binding/target-for identity handoff))
          (binding/unavailable)))))

(defn- ^{:stratum 0} dispatch-target! [{:keys [environment supervised-outcome-fencing? successor-fencing?]} identity root-handoff]
  (anomaly/let-ok [root (or (binding/target-for identity root-handoff) (binding/stale))]
    (cond
      (:placement/stop-fence root) (binding/stale)
      (or (true? supervised-outcome-fencing?) (true? successor-fencing?))
      (anomaly/let-ok [handoff ((if (true? successor-fencing?) fence/fence! fence/fence-root!) environment (binding/stop-root identity) root)
                       target (or (binding/target-for identity handoff) (binding/stale))]
        (if (= (:placement/id root) (get-in target [:placement/stop-fence :stop/root-id]))
          {:target target :new? (= :new (:placement/stop-admission handoff))}
          (binding/stale)))
      :else {:target root :new? true})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stopped! [pinned authority {:placement/keys [acting lease] :as target}]
  ;; Release is also fenced by the lease and independently verifies deletion.
  (when-not (true? (env/placement-deleted? pinned acting lease))
    (env/cancel! pinned acting lease))
  (cleaned! pinned authority target))

(defn ^{:stratum 1} settled? [{:keys [environment authority supervised-outcome-fencing? successor-fencing?] :as options} identity
                               {:placement/keys [id acting lease stop-fence] :as target}]
  (anomaly/let-ok [handoff (placement-evidence/read-attachment environment id)
                   fenced (when stop-fence
                            (let [observed (fenced-target! options identity)]
                              (if (= :anomalies.job-control/not-dispatched (anomaly/subtype observed))
                                (binding/unavailable)
                                observed)))
                   _ (when (or (and (or (true? supervised-outcome-fencing?) (true? successor-fencing?)) (nil? stop-fence))
                               (and stop-fence (not= target fenced)))
                       (binding/unavailable))
                   pinned (pinned-target environment authority target)]
    (cond
      (not= target (binding/target-for identity (cond-> handoff stop-fence (assoc :placement/stop-fence stop-fence)))) (binding/unavailable)
      (and (= :pending (:placement/state handoff))
           (or (true? (:placement/closing? handoff)) (= :cancelled-outcome (:stop/admission stop-fence))))
      (cleaned! pinned authority target)
      (= :pending (:placement/state handoff)) false
      (and (= :settled (:placement/state handoff)) (true? (:placement/closing? handoff)))
      (anomaly/let-ok [deleted? (env/placement-deleted? pinned acting lease)]
        (if (true? deleted?) true (binding/unavailable)))
      :else (binding/unavailable))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} apply-placement! [{:keys [environment authority receipt-store] :as options} identity handoff]
  (anomaly/let-ok [{:keys [target new?]} (dispatch-target! options identity handoff)
                   pinned (pinned-target environment authority target)
                   {:ledger/keys [entry] :as row} (receipt/retain! receipt-store identity target)
                   existing (receipt/confirmed-receipt identity entry)]
    (or existing
        (anomaly/let-ok [_ ((if new? stopped! cleaned!) pinned authority target)]
          (receipt/publish! receipt-store identity target row)))))

(comment (apply-placement! {} {} {}))
