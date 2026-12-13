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
(ns ai.miniforge.job-service.evidence
  "Read evidence references for an authorized run from a trusted projection."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.access :as access]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.service :as service]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} missing []
  (refusal/error :not-found :anomalies.job-service/no-evidence :not-found {}))

(defn- ^{:stratum 0} bind-run [query {:job-store/keys [run scope]}]
  (assoc query :evidence/run-id (:run/id run) :evidence/scope scope))

(defn- ^{:stratum 0} bound-result? [query result]
  (let [identity-keys [:evidence/run-id :evidence/scope :evidence/operation]
        requested-artifact (:evidence/artifact-id query)]
    (and (= (select-keys query identity-keys) (select-keys result identity-keys))
         (or (nil? requested-artifact) (= requested-artifact (get-in result [:evidence/body :artifact-id]))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} visible-body [schema query result]
  (let [body (:evidence/body result)]
    (cond
      (or (nil? result) (= :not-found (:anomaly/type result))) (missing)
      (anomaly/anomaly? result) result
      (and (map? result) (bound-result? query result) (m/validate schema body)) body
      :else (refusal/refusal :fault :anomalies.job-service/invalid-evidence {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-record [svc material run-id query schema]
  (anomaly/let-ok [acting (access/acting svc material)
                   stored (service/readable svc acting run-id)]
    (let [target (bind-run query stored)]
      (if (and (= run-id (:evidence/run-id target)) (:evidence-reader svc))
        (visible-body schema target (injected/called :evidence-reader (:evidence-reader svc) target))
        (missing)))))

(comment
  (read-record {} {} (random-uuid) {} [:map]))
