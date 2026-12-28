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
(ns ai.miniforge.pipeline.core
  (:require [ai.miniforge.pipeline.stage :as stage]
            [ai.miniforge.pipeline.dag :as dag]
            [ai.miniforge.pipeline.messages :as msg])
  (:import [java.util UUID]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} execution-modes
  "N3 §3 execution modes"
  #{:full-refresh :incremental :backfill :reprocess})

(def ^{:stratum 0} publication-policies
  "Whether a run may publish while it leaves records out."
  #{:require-complete :allow-partial})

(defn- ^{:stratum 0} shared-names
  "The names that several stages of `family` in `stages` have."
  [family stages]
  (into [] (keep (fn [[stage-name n]] (when (< 1 n) stage-name)))
        (frequencies (map :stage/name (filter (comp #{family} :stage/family) stages)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} validate-pipeline
  "{:success? true} for a well-formed pipeline whose stages form a DAG, or
   {:success? false :errors [message ...]}."
  [{:pipeline/keys [id name version stages mode input-datasets output-datasets record-id publication]}]
  (let [named      (when (and record-id (vector? stages)) stages)
        publishers (shared-names :publish named)
        validators (shared-names :validate named)
        base-errors
        (cond-> []
          (nil? id)
          (conj (msg/t :pipeline/id-required))

          (not (string? name))
          (conj (msg/t :pipeline/name-must-be-string))

          (not (string? version))
          (conj (msg/t :pipeline/version-must-be-string))

          (not (vector? stages))
          (conj (msg/t :pipeline/stages-must-be-vector))

          (and (vector? stages) (empty? stages))
          (conj (msg/t :pipeline/stages-must-not-be-empty))

          (not (contains? execution-modes mode))
          (conj (msg/t :pipeline/mode-invalid {:allowed execution-modes}))

          (not (or (nil? record-id)
                   (keyword? record-id)
                   (and (vector? record-id) (seq record-id) (every? keyword? record-id))))
          (conj (msg/t :pipeline/record-id-invalid))

          (not (contains? (conj publication-policies nil) publication))
          (conj (msg/t :pipeline/publication-invalid {:allowed publication-policies}))

          (and (= :allow-partial publication) (nil? record-id))
          (conj (msg/t :pipeline/partial-needs-record-id))

          (seq publishers)
          (conj (msg/t :pipeline/publish-names-shared {:names publishers}))

          (seq validators)
          (conj (msg/t :pipeline/validate-names-shared {:names validators}))

          (not (vector? input-datasets))
          (conj (msg/t :pipeline/input-ds-must-be-vector))

          (not (vector? output-datasets))
          (conj (msg/t :pipeline/output-ds-must-be-vector)))

        ;; Validate individual stages
        stage-errors
        (when (and (vector? stages) (seq stages))
          (mapcat
           (fn [s]
             (let [v (stage/validate-stage s)]
               (when-not (:success? v)
                 (map #(msg/t :pipeline/stage-error {:name (:stage/name s) :error %})
                      (:errors v)))))
           stages))

        ;; Validate DAG (no cycles, all deps exist)
        dag-errors
        (when (and (vector? stages) (seq stages))
          (let [stage-ids (set (map :stage/id stages))]
            (mapcat
             (fn [s]
               (for [dep (:stage/dependencies s)
                     :when (not (contains? stage-ids dep))]
                 (msg/t :pipeline/unknown-dependency {:name (:stage/name s) :dep dep})))
             stages)))

        ;; Check for cycles
        cycle-errors
        (when (and (vector? stages) (seq stages))
          (let [order-result (dag/execution-order stages)]
            (when (nil? order-result)
              [(msg/t :pipeline/cycle-detected)])))

        errors (vec (concat base-errors stage-errors dag-errors cycle-errors))]
    (if (empty? errors)
      {:success? true}
      {:success? false :errors errors})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-pipeline
  [opts]
  (let [now (Instant/now)
        pipeline (cond-> opts
                   (nil? (:pipeline/id opts))
                   (assoc :pipeline/id (UUID/randomUUID))

                   (nil? (:pipeline/created-at opts))
                   (assoc :pipeline/created-at now)

                   (nil? (:pipeline/updated-at opts))
                   (assoc :pipeline/updated-at now))
        validation (validate-pipeline pipeline)]
    (if (:success? validation)
      {:success? true :pipeline pipeline}
      {:success? false :errors (:errors validation)})))
