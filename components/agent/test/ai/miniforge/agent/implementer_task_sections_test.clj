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
(ns ai.miniforge.agent.implementer-task-sections-test
  "task-sections is the one predicate list behind both prompt rendering
   and the :implementer/prompt-sections telemetry — so the log can only
   claim what task->text actually rendered."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.agent.implementer.prompt :as impl-prompt]
            [ai.miniforge.repo-index.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} gate-denial
  "One gate's denial in the :task/gate-failures shape."
  [message]
  [{:gate :g :errors [{:message message}]}])

(def ^{:stratum 0} earlier-header
  "The earlier-denials section header, read from the catalog the prompt uses."
  (messages/t :prompt/earlier-gate-failures-header))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} task-sections-mirror-what-renders-test
  (testing "an EMPTY :task/gate-failures is neither rendered nor claimed"
    (let [task {:task/description "x" :task/gate-failures []}]
      (is (= [] (impl-prompt/task-sections task)))
      (is (not (str/includes? (impl-prompt/task->text task) "Gate denial")))))
  (testing "a non-empty denial is both rendered and claimed, in render order"
    (let [task {:task/description "x"
                :task/verify-failures {:test-results {:fail-count 1}}
                :task/gate-failures (gate-denial "m")}]
      (is (= [:task/gate-failures :task/verify-failures]
             (impl-prompt/task-sections task)))
      (is (str/includes? (impl-prompt/task->text task) "Gate denial"))))
  (testing "given latest and earlier denials → both claimed; earlier renders
            under its own header after the latest"
    (let [task {:task/description "x"
                :task/gate-failures (gate-denial "LATEST-DENIAL")
                :task/earlier-gate-failures (gate-denial "EARLIER-DENIAL")}
          text (impl-prompt/task->text task)]
      (is (= [:task/gate-failures :task/earlier-gate-failures]
             (impl-prompt/task-sections task)))
      (is (< (str/index-of text "LATEST-DENIAL")
             (str/index-of text earlier-header)
             (str/index-of text "EARLIER-DENIAL")))))
  (testing "given an EMPTY :task/earlier-gate-failures → neither rendered nor claimed"
    (let [task {:task/description "x" :task/earlier-gate-failures []}]
      (is (= [] (impl-prompt/task-sections task)))
      (is (not (str/includes? (impl-prompt/task->text task) earlier-header))))))
