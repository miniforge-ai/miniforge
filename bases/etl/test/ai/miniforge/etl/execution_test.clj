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
(ns ai.miniforge.etl.execution-test
  "What a run returns when its backend refuses it."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.execution :as execution]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private refusal
  "An anomaly, as a backend answers one."
  (anomaly/anomaly :invalid-input "The backend refuses." {}))

(def ^{:stratum 0} ^:private taken
  "What a backend answers when it takes a plan."
  {:execution/id :run})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} counting
  "A backend's wait that adds one to atom `waits` and answers `refusal`."
  [waits & _]
  (swap! waits inc)
  refusal)

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-run-its-backend-refuses-fails-with-the-backends-anomaly
  (doseq [[label answer expected-waits] [["refuses the plan" refusal 0]
                                         ["takes the plan, then answers the wait with an anomaly" taken 1]]]
    (testing (str "given a backend that " label " → the run fails with that anomaly, after " expected-waits " waits")
      (let [waits (atom 0)]
        (with-redefs [pr-run/submit       (constantly answer)
                      pr-run/await-result (partial counting waits)]
          (let [result (#'execution/run-on-backend nil {} {})]
            (is (schema/failed? result))
            (is (= refusal (:anomaly result)))
            (is (= (:anomaly/message refusal) (:error result)))
            (is (= expected-waits @waits))))))))
