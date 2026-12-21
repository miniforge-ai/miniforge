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
(ns ai.miniforge.compliance-scanner.report-write-test
  "The delta report and the work spec are never written through a
   symbolic link, and `compliance-run!` returns the refusal of a report it
   could not write. The links point into the fixture
   (`repo-write-fixtures`)."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.compliance-scanner.interface :as scanner]
            [ai.miniforge.compliance-scanner.repo-write-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private empty-scan
  "A scan result with no violation and no refused rule."
  {:violations [] :rules-scanned [] :files-scanned 0 :scan-duration-ms 0})

(deftest ^{:stratum 0} a-linked-report-path-is-not-written-test
  (doseq [[label rel write! content] [[".miniforge is a link" ".miniforge" scanner/write-report! {:summary {}}]
                                      ["docs/compliance is a link" "docs/compliance" scanner/write-work-spec! "# spec"]]]
    (testing label
      (fx/with-fixture
        (fn [{:keys [repo outside]}]
          (fx/link! repo rel outside)
          (let [before (fx/tree outside)
                result (write! content repo)]
            (is (= [:invalid-input :symlink] [(:anomaly/type result) (:reason (:anomaly/data result))]))
            (is (= before (fx/tree outside)) "nothing is written outside the repo")))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} compliance-run-returns-the-refusal-of-a-report-it-could-not-write-test
  (fx/with-fixture
    (fn [{:keys [repo outside]}]
      (fx/link! repo ".miniforge" outside)
      (let [result (with-redefs [scanner/scan (constantly empty-scan)]
                     (scanner/compliance-run! repo ".standards" {:rules :all}))]
        (is (anomaly/anomaly? result))
        (is (= :symlink (:reason (:anomaly/data result))))))))
