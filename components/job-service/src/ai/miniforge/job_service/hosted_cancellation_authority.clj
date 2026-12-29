;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.hosted-cancellation-authority
  "Reconfirm the exact attached job and placement under the deployment fence."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unavailable []
  (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {}))

(defn- ^{:stratum 0} placement-unavailable []
  (refusal/refusal :unavailable :anomalies.job-service/hosted-placement-unavailable {}))

(defn- ^{:stratum 0} stale []
  (refusal/error :conflict :anomalies.job-service/stale-control :stale {}))

(defn- ^{:stratum 0} current? [{:control/keys [scope run-id attempt intent intent-hash observed-job-revision]}
                               {stored-scope :job-store/scope run :job-store/run}]
  (let [entry (get-in run [:run/controls (get-in intent [:intent/request :control-id])])]
    (and (= scope stored-scope) (= run-id (:run/id run))
         (= (first scope) (str (:intent/tenant-id intent)))
         (= observed-job-revision (:run/revision run))
         (= :running (get-in run [:run/dimensions :execution :state]))
         (= :cancel (:kind entry)) (= :queued (:state entry))
         (= attempt (:run/attempt run) (:provider-attempt entry))
         (= intent (:intent entry)) (= intent-hash (hash/content-hash intent)))))

(defn- ^{:stratum 0} attached? [successor-fencing? {:control/keys [scope run-id attempt]}
                                {:placement/keys [acting request lease binding state unresolved outcome] :as handoff}]
  (and (if (true? successor-fencing?)
         (#{:pending :settled} state)
         (and (= :pending state) (contains? #{nil :cancelled} outcome)))
       (empty? unresolved) lease binding
       (= scope (access/scope acting))
       (= run-id (:environment/run-id request))
       (= attempt (:placement/attempt handoff))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirm-current! [svc binding stored]
  (let [{:intent/keys [tenant-id principal-id policy-revision request]} (:control/intent binding)]
    (anomaly/let-ok [_ (when-not (current? binding stored) (stale))
                     at (injected/now svc)
                     acting {:acting/tenant-id tenant-id :acting/principal-id principal-id
                             :acting/established-at (str at)}
                     _ (control/confirm-target svc acting (:job-store/run stored) request)
                     _ (write/require-store-ready svc)
                     fresh (control/supervisor-run svc (:control/run-id binding))
                     _ (when-not (current? binding fresh) (stale))
                     decision (access/permitted svc acting (contract/control-action :cancel) (access/run-in fresh))]
      (when-not (= policy-revision (:decision/policy-revision decision)) (stale)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-current-placement! [svc lookup! successor-fencing? binding effect!]
  ;; The service invokes apply under its deployment write fence. The index is
  ;; immutable for the attempt; no run-execution lock is acquired here.
  (anomaly/let-ok [handoff (injected/called :supervised-placement lookup! (:control/run-id binding) (:control/attempt binding))
                   _ (when-not (attached? successor-fencing? binding handoff) (placement-unavailable))
                   stored (control/supervisor-run svc (:control/run-id binding))
                   _ (confirm-current! svc binding stored)]
    (effect! handoff)))

(comment (with-current-placement! {} identity false {} identity))
