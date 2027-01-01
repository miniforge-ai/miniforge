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
(ns ai.miniforge.sandbox-lifecycle.time-test
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.time :as time]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} utc-differences
  (let [before (time/seconds "2016-12-31T23:59:59.9Z")
        during (time/seconds "2016-12-31t23:59:60.0000000001Z")
        after (time/seconds "2017-01-01T00:00:00Z")]
    (is (= 0.1000000001M (- during before)))
    (is (= 0.9999999999M (- after during)))
    (is (= 0M (time/seconds "1970-01-01T00:00:00Z")))
    (is (= -0.5M (time/seconds "1969-12-31T23:59:59.5Z"))))
  (doseq [bad [nil 0 "" "2026-01-01" "2016-12-31T22:59:60Z" "2017-12-31T23:59:60Z" "2016-12-31T23:59:59+00:00"]]
    (is (nil? (time/seconds bad)))))
