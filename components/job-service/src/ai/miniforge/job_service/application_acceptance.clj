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
(ns ai.miniforge.job-service.application-acceptance
  "Authorize the stored acceptance intent before asking the application to act."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stale []
  (refusal/error :conflict :anomalies.job-service/stale-control :stale {}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start-effect! [svc {:job-store/keys [run] :as stored} binding at]
  (let [{:intent/keys [tenant-id principal-id policy-revision request]} (:acceptance/intent binding)
        acting {:acting/tenant-id tenant-id :acting/principal-id principal-id :acting/established-at (str at)}
        {:keys [expected]} request]
    (if (and (= (inc (:job-revision expected)) (:run/revision run))
             (= :validated (get-in run [:run/dimensions :domain :state]))
             (= (:candidate-hash expected) (:run/candidate-hash run)))
      (anomaly/let-ok [decision (access/allowed svc acting :run/accept (access/run-in stored))
                       _ (when-not (= policy-revision (:decision/policy-revision decision)) (stale))
                       _ (control/confirm-target svc acting run request)
                       _ (write/require-ready svc)]
        (write/commit! svc #(injected/called :acceptance-effect (:apply-acceptance! svc) binding)))
      (stale))))

(comment
  (start-effect! {} {} {} nil))
