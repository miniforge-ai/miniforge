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
(ns ai.miniforge.etl.qualification.admitted-plan-summary
  "One run of the admitted-plan gate's pipeline as plain data, in one shape
   whatever ran it, so two runs compare with =."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-registry :as registry]
   [clojure.java.io :as io])
  (:import
   (java.io File)
   (java.nio.file Files)
   (java.security MessageDigest)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sha-256 [^File file]
  (.formatHex (HexFormat/of)
              (.digest (MessageDigest/getInstance "SHA-256") (Files/readAllBytes (.toPath file)))))

(defn- ^{:stratum 0} quality-summary
  "The quality report's counts and each rejected record's index and rule."
  [{:report/keys [total violations]} outcome]
  {:total      total
   :rejected   (:stage.outcome/rejected outcome)
   :violations (mapv #(select-keys % [:record-index :rule-id]) violations)})

(defn- ^{:stratum 0} graph
  "Each stage's dependencies by stage id: the stages the run was given, and
   the children it spawned."
  [stages stage-runs]
  (into {}
        (map (juxt :stage/id (comp set :stage/dependencies)))
        (concat stages (mapcat :stage/spawns stage-runs))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stage-summary
  "How one stage ended, and the ids of the children it spawned."
  [{:keys [status quality-report] :stage/keys [name outcome spawns]}]
  (cond-> {:name      name
           :status    status
           :outcome   (:stage.outcome/kind outcome)
           :artifacts (:stage.outcome/artifacts outcome)
           :children  (mapv :stage/id spawns)}
    quality-report (assoc :quality (quality-summary quality-report outcome))))

(defn- ^{:stratum 1} artifact
  "The published file's name, size and SHA-256, or nil when there is none."
  [dir]
  (let [file (io/file dir registry/artifact-name)]
    (when (.isFile file)
      {:name   registry/artifact-name
       :bytes  (.length file)
       :sha256 (sha-256 file)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} summary
  "What a run given `stages` did: ids, graph, each stage's end, every
   extract and published record, the artifact, and how each connection saw
   its credential."
  [stages result calls dir]
  (let [{:pipeline-run/keys [pipeline-id status stage-runs]} (:pipeline-run result)]
    {:run-id      pipeline-id
     :status      status
     :graph       (graph stages stage-runs)
     :stages      (into {} (map (juxt :stage/id stage-summary)) stage-runs)
     :extracted   (vec (sort (keep #(when (= :extract (:call %)) (:resource %)) calls)))
     :published   (into [] (mapcat #(when (= :publish (:call %)) (:records %))) calls)
     :artifact    (artifact dir)
     :credentials (into (sorted-map) (keep #(when (= :connect (:call %)) ((juxt :resource :credential) %))) calls)}))

(comment
  (summary [] {} [] "target"))
