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
(ns ai.miniforge.pipeline-config.plan-binding
  "Worker-side binding of an admitted plan. The environment and inputs must
   hash to the plan's hashes before the environment's placeholders are
   interpolated, so credentials resolve on the worker after admission."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.pipeline-config.env :as env]
   [ai.miniforge.pipeline-config.messages :as msg]
   [ai.miniforge.pipeline-config.resolver :as resolver]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} hash-matches?
  "An absent value hashes as an empty map, as admission hashed it."
  [hashes supplied k]
  (= (get hashes k) (hash/content-hash (get supplied k {}))))

(defn- ^{:stratum 0} bound-pipeline
  [plan supplied resolution-context]
  (let [environment   (env/resolve-env-vars (:environment supplied))
        stage-configs (env/extract-stage-configs environment)
        context       (assoc resolution-context :stage-configs stage-configs)
        stages        (mapv (partial resolver/resolve-stage-refs context) (:plan/stages plan))]
    (assoc (:plan/pipeline plan)
           :pipeline/id     (:plan/run-id plan)
           :pipeline/stages stages)))

(defn- ^{:stratum 0} mismatch-failure
  [field]
  (let [text  (msg/system-t :anomaly/bind-hash-mismatch {:field (name field)})
        cause (anomaly/anomaly :invalid-input text {:bind/mismatch field})]
    (schema/failure :pipeline text {:bind/mismatch field
                                    :anomaly       cause})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} mismatched
  [plan supplied]
  (first (remove (partial hash-matches? (:plan/hashes plan) supplied) [:environment :inputs])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind-plan
  [plan supplied resolution-context]
  (if-let [field (mismatched plan supplied)]
    (mismatch-failure field)
    (schema/success :pipeline (bound-pipeline plan supplied resolution-context))))

(comment
  (bind-plan {:plan/hashes {}} {} {}))
