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
(ns ai.miniforge.workflow-compliance-scanner.execute-refusal-test
  "The :compliance-execute phase fails when its run left the repo off where
   it started, and counts the files it refused. Kept apart from
   `phases-test`, which measures 4 layers (rule 210)."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.anomaly.interface                  :as anomaly]
   [ai.miniforge.compliance-scanner.interface       :as compliance-scanner]
   [ai.miniforge.workflow-compliance-scanner.phases :as phases]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private link-refusal
  "The refusal of a file not patched because it is a link."
  (anomaly/anomaly :invalid-input "src/a.clj: not read or written" {:file "src/a.clj" :reason :symlink}))

(def ^{:stratum 0} ^:private return-refusal
  "The refusal of a run that could not switch the repo back."
  (anomaly/anomaly :fault "could not be switched back to main"
                   {:file "." :reason :return-failed :start [:branch "main"]}))

(defn- ^{:stratum 0} run-execute-phase
  "Run the phase's enter and leave with `execute!` fixing one violation and
   refusing `refused`."
  [refused]
  (with-redefs [compliance-scanner/execute! (constantly {:prs [{:pr-url "https://example.com/pull/1"}]
                                                         :violations-fixed 1
                                                         :files-changed    1
                                                         :files-refused    refused})]
    (phases/leave-compliance-execute
     (phases/enter-compliance-execute
      {:execution/id            (random-uuid)
       :execution/input         {:repo-path "/tmp/test-repo"}
       :execution/metrics       {:duration-ms 0}
       :execution/phase-results {}}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-repo-left-off-its-start-fails-the-execute-phase-test
  (let [ctx (run-execute-phase [link-refusal return-refusal])]
    (is (= :failed (get-in ctx [:phase :status])))
    (is (= {:message (:anomaly/message return-refusal) :data (:anomaly/data return-refusal)}
           (get-in ctx [:phase :error])))
    (is (nil? (get-in ctx [:execution :phases-completed])))
    (testing "what the run did is still reported"
      (is (= 2 (get-in ctx [:phase :metrics :files-refused])))
      (is (= 1 (get-in ctx [:execution/phase-results :compliance-execute :result :output :violations-fixed]))))))

(deftest ^{:stratum 1} a-refused-file-is-counted-and-the-phase-completes-test
  (doseq [refused [[] [link-refusal]]]
    (let [ctx (run-execute-phase refused)]
      (is (= :completed (get-in ctx [:phase :status])))
      (is (nil? (get-in ctx [:phase :error])))
      (is (= (count refused) (get-in ctx [:phase :metrics :files-refused])))
      (is (= [:compliance-execute] (get-in ctx [:execution :phases-completed]))))))
