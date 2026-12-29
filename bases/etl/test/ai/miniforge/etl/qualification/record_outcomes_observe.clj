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
(ns ai.miniforge.etl.qualification.record-outcomes-observe
  "Runs every fixture of the record outcomes gate and gathers what the
   criteria judge."
  (:require
   [ai.miniforge.etl.qualification.files :refer [with-temp-dir]]
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.etl.qualification.record-outcomes-runs :as runs]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} faults
  "The fixtures that run alone, each against a service of its own."
  (vec (concat fx/complete-policy fx/broken-validators fx/broken-receipts)))

(defn- ^{:stratum 0} fault-run
  "{fixture-id run} for `fault`, run alone in a directory of its own under
   `dir`, against a service of its own."
  [dir {:fixture/keys [id] :as fault}]
  (runs/run-in-order (io/file dir (name id)) [fault]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observe-in
  "{fixture-id run} for every fixture, with the files of the runs under
   `dir`."
  [dir]
  (into (runs/run-in-order dir fx/deliveries) (mapcat (partial fault-run dir)) faults))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe
  "{fixture-id run} for every fixture. The recoveries run against the same
   service as the run they go on from, every fault against one of its own."
  []
  (with-temp-dir observe-in))

(comment
  (keys (observe)))
