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
(ns ai.miniforge.workflow-compliance-scanner.plan-write-refusal-test
  "The :compliance-plan phase fails when its work spec or delta report was
   not written, as for a path through a symbolic link in the scanned repo,
   and hands execute no plan. Kept apart from `phases-test`, which measures
   4 layers (rule 210)."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.anomaly.interface                  :as anomaly]
   [ai.miniforge.compliance-scanner.interface       :as compliance-scanner]
   [ai.miniforge.workflow-compliance-scanner.phases :as phases]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private refusal
  "A writer's refusal of a path through a link."
  (anomaly/anomaly :invalid-input "docs/compliance/x.md: not read or written"
                   {:file "docs/compliance/x.md" :reason :symlink}))

(defn- ^{:stratum 0} run-plan-phase
  "Run the phase's enter and leave with the work spec writer returning
   `spec` and the delta report writer returning `report`."
  [spec report]
  (with-redefs [compliance-scanner/plan                (fn [& _] {:dag-tasks [] :work-spec "# spec"})
                compliance-scanner/write-work-spec!    (constantly spec)
                compliance-scanner/write-delta-report! (constantly report)]
    (phases/leave-compliance-plan
     (phases/enter-compliance-plan
      {:execution/id            (random-uuid)
       :execution/input         {:repo-path "/tmp/test-repo"}
       :execution/metrics       {:duration-ms 0}
       :execution/phase-results {}}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-report-not-written-fails-the-plan-phase-test
  (doseq [[label spec report] [["the work spec is refused" refusal "/r/.miniforge/compliance-report.edn"]
                               ["the delta report is refused" "/r/docs/compliance/x.md" refusal]]]
    (testing label
      (let [ctx (run-plan-phase spec report)]
        (is (= :failed (get-in ctx [:phase :status])))
        (is (= (:anomaly/data refusal) (get-in ctx [:phase :error :data])))
        (is (nil? (get-in ctx [:execution/phase-results :compliance-plan :result :output :plan]))
            "execute is handed no plan")
        (is (nil? (get-in ctx [:execution :phases-completed]))))))
  (testing "both written: the phase completes"
    (let [ctx (run-plan-phase "/r/docs/compliance/x.md" "/r/.miniforge/compliance-report.edn")]
      (is (= :completed (get-in ctx [:phase :status])))
      (is (= [:compliance-plan] (get-in ctx [:execution :phases-completed]))))))
