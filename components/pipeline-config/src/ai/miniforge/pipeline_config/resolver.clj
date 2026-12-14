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
(ns ai.miniforge.pipeline-config.resolver
  "Symbolic ref resolution for pipeline EDN configs.
   Pure function: takes EDN config + resolution context, returns resolved map."
  (:require [ai.miniforge.pipeline-config.rule-resolution :as rules])
  (:import [java.util UUID]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} resolve-stage-config
  "Resolve quality pack rules within stage config, if present."
  [rule-registry config]
  (if-let [pack (:stage/quality-pack config)]
    (assoc config :stage/quality-pack (rules/resolve-quality-pack rule-registry pack))
    config))

(defn- ^{:stratum 0} with-dependency-ids
  [name->id stage]
  (update stage :stage/dependencies (partial mapv name->id)))

(defn- ^{:stratum 0} with-environment-config
  [stage-configs stage]
  (let [environment-config (get stage-configs (:stage/name stage))]
    (cond-> stage
      environment-config (update :stage/config merge environment-config))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolve-stage-refs
  "Resolve a stage's symbolic refs against a resolution context: the
   environment's config for the stage merged into its own, then its
   connector ref, its datasets and the merged config's quality pack rules.
   Leaves :stage/id and :stage/dependencies alone."
  [{:keys [connector-refs dataset-refs rule-registry stage-configs]} stage]
  (let [merged (with-environment-config stage-configs stage)]
    (cond-> merged
      (:stage/connector-ref merged) (update :stage/connector-ref #(get connector-refs % %))
      true                          (update :stage/input-datasets (partial mapv #(get dataset-refs % %)))
      true                          (update :stage/output-datasets (partial mapv #(get dataset-refs % %)))
      (:stage/config merged)        (update :stage/config (partial resolve-stage-config rule-registry)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-pipeline
  "Resolve an EDN pipeline config into a runnable pipeline definition.
   Assigns UUIDs to stages, resolves symbolic connector/dataset refs,
   resolves stage dependencies by name→id, and hydrates quality rules.

   resolution-context keys:
     :connector-refs  — {keyword → UUID} map
     :dataset-refs    — {keyword → UUID} map
     :rule-registry   — {keyword → rule-fn-or-resolver} map
     :stage-configs   — {stage-name → config-map} map"
  [edn-config resolution-context]
  (let [;; Assign UUIDs to each stage
        stages-with-ids (mapv #(assoc % :stage/id (UUID/randomUUID))
                              (:pipeline/stages edn-config))

        ;; Build name→id index for dependency resolution
        name->id (into {} (map (juxt :stage/name :stage/id)) stages-with-ids)

        ;; Resolve dependencies from stage names → stage IDs, then every
        ;; symbolic ref within each stage
        resolved-stages
        (mapv (comp (partial resolve-stage-refs resolution-context)
                    (partial with-dependency-ids name->id))
              stages-with-ids)

        now (Instant/now)]
    (assoc edn-config
           :pipeline/id         (UUID/randomUUID)
           :pipeline/stages     resolved-stages
           :pipeline/created-at now
           :pipeline/updated-at now)))

(comment
  (resolve-stage-refs {:connector-refs {:conn/in :uuid-of-in}}
                      {:stage/name "Ingest" :stage/connector-ref :conn/in}))
