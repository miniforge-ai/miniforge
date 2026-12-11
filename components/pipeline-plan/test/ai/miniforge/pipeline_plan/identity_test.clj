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
(ns ai.miniforge.pipeline-plan.identity-test
  (:require
   [ai.miniforge.pipeline-plan.interface :as plan]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private zero-id #uuid "00000000-0000-0000-0000-000000000000")

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-child-ids-derive-from-the-parent-and-name
  (testing "given a parent id and a child name → the same name-based id in any process"
    (is (= #uuid "287e4576-2600-32c4-9e5e-eeb0d57b967e" (plan/child-stage-id zero-id "Notes #1"))))
  (testing "given another name or another parent → another id"
    (is (not= (plan/child-stage-id zero-id "Notes #1") (plan/child-stage-id zero-id "Notes #2")))
    (is (not= (plan/child-stage-id zero-id "Notes #1")
              (plan/child-stage-id (plan/child-stage-id zero-id "Notes #1") "Notes #1"))))
  (testing "given a run id and a stage's name → a child id apart from that stage's id"
    (let [admitted (plan/admit {:request/key      "nightly/2026-12-11"
                                :request/pipeline {:pipeline/name   "P"
                                                   :pipeline/stages [{:stage/name   "A"
                                                                      :stage/family :ingest}]}}
                               nil)
          stage-a  (first (:plan/stages admitted))]
      (is (not= (:stage/id stage-a) (plan/child-stage-id (:plan/run-id admitted) "A"))))))

(comment
  (plan/child-stage-id zero-id "Notes #1"))
