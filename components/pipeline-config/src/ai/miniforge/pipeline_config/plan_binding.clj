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
   pass admission's value checks and hash to the plan's hashes before the
   environment's placeholders are interpolated, so credentials resolve on
   the worker after admission."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.pipeline-config.env :as env]
   [ai.miniforge.pipeline-config.messages :as msg]
   [ai.miniforge.pipeline-config.resolver :as resolver]
   [ai.miniforge.pipeline-plan.interface :as plan]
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

(defn- ^{:stratum 0} inadmissible
  "The first of the supplied environment and inputs that fails admission's
   value checks, or nil. Its hash cannot stand for it: content hashing
   collapses some distinct values, such as 1 and 1.0 in one set, and
   throws on others."
  [supplied]
  (first (remove #(plan/plain-value? (get supplied % {})) [:environment :inputs])))

(defn- ^{:stratum 0} stage-configs-shaped?
  "True when the environment's :env/stages, if present, maps stage names to
   config maps (or nil), the shape stage resolution merges into each
   stage's config. Admission requires only that the environment is a map,
   so `{:env/stages {\"Ingest\" 42}}` is admitted, and merging 42 throws."
  [environment]
  (let [stages (:env/stages environment)]
    (or (nil? stages)
        (and (map? stages) (every? (some-fn nil? map?) (vals stages))))))

(defn- ^{:stratum 0} stage-shaped?
  "True when a plan stage has the shape stage resolution reads: its config
   nil or a map, its datasets nil or sequential. Admission's schema leaves
   these fields to the pipeline file, so a config of 42 or datasets of :raw
   are admitted, and merging into or mapping over them throws."
  [stage]
  (and ((some-fn nil? map?) (:stage/config stage))
       ((some-fn nil? sequential?) (:stage/input-datasets stage))
       ((some-fn nil? sequential?) (:stage/output-datasets stage))))

(defn- ^{:stratum 0} bind-failure
  "An :invalid-input schema/failure whose `data-key` names `field`."
  [message-key data-key field]
  (let [text  (msg/system-t message-key {:field (name field)})
        cause (anomaly/anomaly :invalid-input text {data-key field})]
    (schema/failure :pipeline text {data-key field
                                    :anomaly  cause})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} mismatched
  [plan supplied]
  (first (remove (partial hash-matches? (:plan/hashes plan) supplied) [:environment :inputs])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind-plan
  [plan supplied resolution-context]
  (let [unplain   (inadmissible supplied)
        mismatch  (when-not unplain (mismatched plan supplied))
        malformed (and (not (or unplain mismatch))
                       (not (stage-configs-shaped? (get supplied :environment {}))))
        unshaped  (not (every? stage-shaped? (:plan/stages plan)))]
    (cond
      unplain   (bind-failure :anomaly/bind-not-plain-data :bind/not-plain-data unplain)
      mismatch  (bind-failure :anomaly/bind-hash-mismatch :bind/mismatch mismatch)
      malformed (bind-failure :anomaly/bind-malformed-environment :bind/malformed :environment)
      unshaped  (bind-failure :anomaly/bind-malformed-stage :bind/malformed :plan)
      :else     (schema/success :pipeline (bound-pipeline plan supplied resolution-context)))))

(comment
  (bind-plan {:plan/hashes {}} {} {}))
