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
(ns ai.miniforge.workflow-compliance-scanner.scan-refusal-test
  "The :compliance-scan phase fails when the scan refused a rule: a refused
   rule did not run, so the scan is incomplete. Kept apart from
   `phases-test`, which measures 4 layers (rule 210)."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.compliance-scanner.interface       :as compliance-scanner]
   [ai.miniforge.workflow-compliance-scanner.phases :as phases]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} clean-scan-result
  {:violations    []
   :rules-scanned [:std/clojure]
   :files-scanned 1
   :duration-ms   42})

(def ^{:stratum 0} refusal
  {:anomaly/type    :invalid-input
   :anomaly/message "rule :std/x has a glob that does not compile"
   :anomaly/data    {:rule/id :std/x}
   :anomaly/at      (java.time.Instant/now)})

(defn ^{:stratum 0} run-scan-phase
  "Run the phase's enter and leave over a scan that returns `scan-result`."
  [scan-result]
  (with-redefs [compliance-scanner/scan (fn [_repo _standards _opts] scan-result)]
    (phases/leave-compliance-scan
     (phases/enter-compliance-scan
      {:execution/id            (random-uuid)
       :execution/input         {:repo-path "/tmp/test-repo" :rules :always-apply}
       :execution/metrics       {:duration-ms 0}
       :execution/phase-results {}}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} refused-rule-fails-compliance-scan-phase-test
  (testing "a scan that refused a rule fails the phase, with the refusals in the error data"
    (let [left-ctx (run-scan-phase (assoc clean-scan-result :rules-refused [refusal]))]
      (is (= :failed (get-in left-ctx [:phase :status])))
      (is (= [refusal] (get-in left-ctx [:phase :error :data :rules-refused])))
      (is (re-find #"Scan incomplete: 1 refusal" (get-in left-ctx [:phase :error :message])))
      (is (= :error (get-in left-ctx [:execution/phase-results :compliance-scan :result :status])))
      (is (nil? (get-in left-ctx [:execution :phases-completed]))
          ":compliance-scan is not counted as completed")))
  (testing "the same scan with nothing refused completes the phase"
    (let [left-ctx (run-scan-phase clean-scan-result)]
      (is (= :completed (get-in left-ctx [:phase :status])))
      (is (nil? (get-in left-ctx [:phase :error])))
      (is (= [:compliance-scan] (get-in left-ctx [:execution :phases-completed]))))))
