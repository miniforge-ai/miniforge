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
(ns ai.miniforge.pipeline-plan.identity
  "Stable ids. A run id derives from the request key, a stage id from the
   run id and the stage's name, and a spawned child's id from its parent's
   id and the child's name, as name-based UUIDs, so admitting the same
   request again, or spawning the same child name under the same parent,
   gives the same ids in any process."
  (:require
   [clojure.string :as str])
  (:import
   (java.nio.charset StandardCharsets)
   (java.util UUID)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} name-uuid [& parts]
  (UUID/nameUUIDFromBytes (.getBytes ^String (str/join "\n" parts) StandardCharsets/UTF_8)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-id
  "The run id for `request-key`."
  [request-key]
  (name-uuid "miniforge.pipeline-plan/run" request-key))

(defn ^{:stratum 1} stage-id
  "The id of the stage named `stage-name` in run `run-id`."
  [run-id stage-name]
  (name-uuid "miniforge.pipeline-plan/stage" (str run-id) stage-name))

(defn ^{:stratum 1} child-stage-id
  "The id of the child named `child-name` that the stage with id
   `parent-id` spawns."
  [parent-id child-name]
  (name-uuid "miniforge.pipeline-plan/child-stage" (str parent-id) child-name))

(comment
  (stage-id (run-id "nightly/2026-12-10") "Ingest PRs")
  (child-stage-id (stage-id (run-id "nightly/2026-12-10") "Ingest PRs") "Notes #1"))
