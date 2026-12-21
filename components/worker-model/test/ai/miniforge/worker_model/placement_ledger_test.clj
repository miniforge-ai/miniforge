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
(ns ai.miniforge.worker-model.placement-ledger-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.worker-model.placement-ledger :as placement]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-readiness-shares-one-in-flight-probe
  (let [entered (promise)
        release (promise)
        calls (atom 0)
        probe (placement/bounded-probe #(do (swap! calls inc) (deliver entered true) @release))
        first (future (probe))]
    (try
      (is (true? (deref entered 2000 false)))
      (future (Thread/sleep 100) (deliver release true))
      (is (true? (probe)))
      (is (true? (deref first 2000 false)))
      (is (= 1 @calls))
      (finally (deliver release true)))))

(deftest ^{:stratum 0} test-readiness-wait-and-peer-contention-are-bounded
  (let [release (promise)
        calls (atom 0)
        probe (placement/bounded-probe #(do (swap! calls inc) @release))
        busy (anomaly/sub-anomaly :conflict :anomalies.execution-grant/admission-busy "fixture busy" {})
        attempts (atom 0)
        retry (placement/bounded-probe #(if (= 1 (swap! attempts inc)) busy true))]
    (try
      (is (false? (probe)))
      (is (false? (probe)))
      (is (= 1 @calls))
      (is (true? (retry)))
      (is (= 2 @attempts))
      (finally (deliver release true)))))
