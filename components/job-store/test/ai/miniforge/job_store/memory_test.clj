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
(ns ai.miniforge.job-store.memory-test
  "The memory adapter refuses a history that no longer replays to its run."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-store.conformance-scenario :as sc]
   [ai.miniforge.job-store.interface :as job-store]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} history-that-does-not-replay-test
  (let [s (job-store/memory-store)]
    (job-store/create-run! s (sc/submission ["tenant-a"] "key-1" :a 1))
    (job-store/append-event! s (sc/id 1) 0 (first sc/path))
    (swap! (:state s) assoc-in [:runs (sc/id 1) :job-store/events] [])
    (let [refused (job-store/run-history s (sc/id 1))]
      (is (= [:anomalies.job-store/history-broken :job-store/replay-mismatch]
             [(anomaly/subtype refused) (get-in refused [:anomaly/data :job-store/detail])])))))
