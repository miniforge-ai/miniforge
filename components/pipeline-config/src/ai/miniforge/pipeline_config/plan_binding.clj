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
  "Worker-side binding of an admitted plan: the run's stages, with the ids
   and dependencies admission gave them, resolved against this worker's
   connectors, datasets, rule registry and environment. Binding refuses an
   environment or inputs that do not hash to what was admitted, and only
   then interpolates the environment's placeholders, so credentials resolve
   on the worker after admission."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.pipeline-config.env :as env]
   [ai.miniforge.pipeline-config.messages :as msg]
   [ai.miniforge.pipeline-config.resolver :as resolver]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} hash-matches?
  "True when `supplied`'s value under `k` hashes to the plan's hash for it.
   An absent value hashes as an empty map, as admission hashed it."
  [hashes supplied k]
  (= (get hashes k) (hash/content-hash (get supplied k {}))))

(defn- ^{:stratum 0} bound-pipeline
  "The plan's pipeline with its stages resolved. Stage configs come from the
   environment after its placeholders are interpolated. The pipeline carries
   the plan's run id: it is bound for that run."
  [plan supplied resolution-context]
  (let [environment   (env/resolve-env-vars (get supplied :environment {}))
        stage-configs (env/extract-stage-configs environment)
        context       (assoc resolution-context :stage-configs stage-configs)
        stages        (mapv (partial resolver/resolve-stage-refs context) (:plan/stages plan))]
    (assoc (:plan/pipeline plan)
           :pipeline/id     (:plan/run-id plan)
           :pipeline/stages stages)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} mismatched
  "The first of :environment and :inputs that does not hash to the plan's
   hash, or nil."
  [plan supplied]
  (first (remove (partial hash-matches? (:plan/hashes plan) supplied) [:environment :inputs])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind-plan
  "Bind an admitted `plan` (from pipeline-plan admit or decode) for
   execution. `supplied` is {:environment <as written, placeholders
   unresolved> :inputs <map>}; `resolution-context` holds this worker's
   :connector-refs, :dataset-refs and :rule-registry. Returns schema/success
   with :pipeline, or an :invalid-input schema/failure whose :bind/mismatch
   names the field (:environment or :inputs) whose hash differs from the
   plan's. Nothing is minted: stage ids and dependencies are the plan's."
  [plan supplied resolution-context]
  (if-let [field (mismatched plan supplied)]
    (let [text  (msg/t :bind/hash-mismatch {:field (name field)})
          cause (anomaly/anomaly :invalid-input text {:bind/mismatch field})]
      (schema/failure :pipeline text {:bind/mismatch field
                                      :anomaly       cause}))
    (schema/success :pipeline (bound-pipeline plan supplied resolution-context))))

(comment
  (bind-plan {:plan/hashes {}} {} {}))
