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
(ns ai.miniforge.job-service.write
  "Keep admission and execution claims closed while store writes or ownership are uncertain."
  (:require
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} store-ready?
  "Confirm the job store and deployment ownership for durable controls."
  [{:keys [store-write-ready? ownership-ready?]}]
  (and (true? (injected/called :store-write-ready store-write-ready?))
       (true? (injected/called :ownership-ready ownership-ready?))))

(defn- ^{:stratum 0} refused []
  (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ready? [svc]
  (and (store-ready? svc) (runner/write-ready? (:runner svc))))

(defn ^{:stratum 1} require-store-ready
  "Pre-start controls require the job ledger and deployment ownership."
  [svc]
  (when-not (store-ready? svc) (refused)))

(defn ^{:stratum 1} commit!
  "Run one admission or claim write inside an optional deployment fence."
  [svc commit!]
  (if-let [fence (:write-fence! svc)]
    (injected/called :write-fence fence commit! (refused))
    (commit!)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} require-ready [svc]
  (when-not (ready? svc) (refused)))

(comment
  (ready? {:store-write-ready? (constantly true) :ownership-ready? (constantly false)}))
