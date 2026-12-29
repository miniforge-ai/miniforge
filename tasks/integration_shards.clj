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
(ns integration-shards
  "Disjoint slices of the same project tests that run locally, in discovery order."
  (:require [ai.miniforge.bb-test-runner.interface :as bb-test-runner]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private project-test-roots
  "Directories, relative to projects/<name>, whose *_test.clj files
   `bb test:integration` runs. Discovered on disk rather than listed by
   hand: a hand list silently left new integration tests unrun.
   projects/miniforge/e2e is left out on purpose — it needs a real claude
   CLI or Docker (see its README)."
  {"miniforge"          ["test" "integration"]
   "job-service"        ["test"]
   "miniforge-core"     ["test"]
   "data-foundry"       ["test"]
   "agent-environments" ["test"]
   "qualification"      ["test"]
   "sandbox"            ["test"]})

(defn- ^{:stratum 0} shard-of [test-ns]
  ;; The two slow groups each took about 18 minutes on CI run 51886167221.
  ;; New namespace families always land in remaining, never outside CI.
  (case (second (re-find #"^ai\.miniforge\.([^.]+)\." test-ns))
    "phase-opsv" "opsv"
    ("execution-grant" "file-durability" "control-plane") "authority"
    "remaining"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} discovered-project-tests
  "Every *_test.clj namespace under `project`'s test roots, as sorted
   strings."
  [project]
  (->> (get project-test-roots project)
       (map #(str "projects/" project "/" %))
       bb-test-runner/discover-test-namespaces
       (map (comp str :ns))
       sort
       vec))

(defn ^{:stratum 1} select-tests
  "A sorted project map, unfiltered for a local run or restricted to one CI
   shard. Empty discovery is an error even if the shard would omit that project."
  [projects shard]
  (doseq [[project tests] projects]
    (when (empty? tests)
      (throw (ex-info "No integration tests discovered in project" {:project project}))))
  (let [selected (into (sorted-map)
                       (for [[project tests] projects
                             :let [group (if (nil? shard)
                                           tests
                                           (filterv #(= shard (shard-of %)) tests))]
                             :when (seq group)]
                         [project group]))]
    (when (empty? selected)
      (throw (ex-info "Unknown or empty integration shard" {:shard shard})))
    selected))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} plan [shard]
  (let [projects (into {} (map (juxt identity discovered-project-tests)) (keys project-test-roots))]
    (select-tests projects shard)))
