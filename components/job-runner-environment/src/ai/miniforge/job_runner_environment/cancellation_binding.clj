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
(ns ai.miniforge.job-runner-environment.cancellation-binding
  "Correlate a provider-control intent to the exact attached placement."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private t
  (messages/create-translator "config/job-runner-environment/messages/system.edn" :job-runner-environment/messages))

(defn ^{:stratum 0} identity-for [{:control/keys [scope run-id attempt intent intent-hash]}]
  (let [{:intent/keys [tenant-id request]} intent]
    (when (and (= :cancel (:kind request)) (uuid? (:control-id request))
               (vector? scope) (= 2 (count scope)) (every? string? scope)
               (uuid? tenant-id) (= (str tenant-id) (first scope))
               (uuid? run-id) (pos-int? attempt) (= intent-hash (hash/content-hash intent)))
      {:control/scope scope :control/run-id run-id :control/attempt attempt
       :control/id (:control-id request) :control/intent-hash intent-hash})))

(defn ^{:stratum 0} stop-root [{:control/keys [scope run-id attempt id intent-hash]}]
  {:stop/scope scope :stop/run-id run-id :stop/job-attempt attempt
   :stop/control-id id :stop/intent-hash intent-hash})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} target-for [{:control/keys [scope run-id attempt] :as identity}
                              {:placement/keys [id acting request lease binding stop-fence] :as handoff}]
  (let [target (select-keys handoff [:placement/id :placement/acting :placement/request :placement/lease :placement/binding])
        worker-attempt (if stop-fence (:stop/worker-attempt stop-fence) attempt)]
    (when (and (string? id) (= id (:environment/placement-id request))
               (m/validate tenancy/ActingContext acting) (m/validate env/Request request)
               (m/validate env/Lease lease) (m/validate worker/Binding binding)
               (= scope (mapv str [(:acting/tenant-id acting) (:acting/principal-id acting)]))
               (= worker-attempt (:placement/attempt handoff) (:worker/attempt binding))
               (or (nil? stop-fence)
                   (and (= (stop-root identity) (:stop/root stop-fence))
                        (= id (:stop/placement-id stop-fence))
                        (string? (:stop/root-id stop-fence))
                        (#{:cancelled-outcome :continuation-stopped} (:stop/admission stop-fence))
                        (= (:stop/target-digest stop-fence) (hash/content-hash target))))
               (= (:placement/grant-id handoff) (:worker/grant-id binding))
               (= (:placement/config-digest handoff) (:worker/config-digest binding))
               (= run-id (:environment/run-id request) (:lease/run-id lease) (:worker/run-id binding))
               (= (:acting/tenant-id acting) (:environment/tenant-id request) (:lease/tenant-id lease) (:worker/tenant-id binding))
               (= (:acting/principal-id acting) (:environment/principal-id request) (:worker/principal-id binding))
               (= (:environment/task-id request) (:lease/task-id lease) (:worker/task-id binding))
               (= (:lease/environment-uid lease) (:worker/environment-uid binding))
               (= (:lease/generation lease) (:worker/lease-generation binding)))
      (cond-> target stop-fence (assoc :placement/stop-fence stop-fence)))))

(defn ^{:stratum 1} stale []
  (anomaly/sub-anomaly :conflict :anomalies.job-runner-environment/stale-cancellation
                       (t :anomalies.job-runner-environment/stale-cancellation) {}))

(defn ^{:stratum 1} unavailable []
  (anomaly/sub-anomaly :unavailable :anomalies.job-runner-environment/cancellation-unavailable
                       (t :anomalies.job-runner-environment/cancellation-unavailable) {}))

(defn ^{:stratum 1} not-dispatched []
  (anomaly/sub-anomaly :not-found :anomalies.job-control/not-dispatched
                       (t :anomalies.job-control/not-dispatched) {}))

(comment (identity-for {}))
