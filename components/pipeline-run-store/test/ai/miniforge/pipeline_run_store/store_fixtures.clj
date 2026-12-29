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
(ns ai.miniforge.pipeline-run-store.store-fixtures
  "A run store in a directory of the test's own."
  (:require
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.pipeline-run-store.run-fixtures :refer [admitted]]
   [clojure.java.io :as io])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :dynamic true :doc "A directory of this test's own."} *dir* nil)

(defn ^{:stratum 0} in-own-directory
  "A fixture that gives each test an empty directory and deletes it."
  [test-fn]
  (let [dir (.toFile (Files/createTempDirectory "run-store" (into-array FileAttribute [])))]
    (try
      (binding [*dir* dir] (test-fn))
      (finally
        (run! io/delete-file (reverse (file-seq dir)))))))

(def ^{:stratum 0} run-id (:plan/run-id admitted))

(def ^{:stratum 0} wanted {:plan admitted :implementation {:runner/version 1}})

(defn ^{:stratum 0} reason
  "The type and the named reason of an anomaly."
  [refused]
  [(:anomaly/type refused) (get-in refused [:anomaly/data :refusal/reason])])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} store
  "The test's store, opened again each time, as a new process would."
  []
  (run-store/open-store (io/file *dir* ".runs")))

(comment
  (in-own-directory #(run-store/start-run! (store) wanted)))
