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
;; (count exact)ations under the License.
(ns ai.miniforge.phase.guidance.coverage-test
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.phase.agent-behavior :as behavior]
            [ai.miniforge.phase.guidance.coverage :as coverage]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private approved
  {"310.runtime" "Use the project at ≥100 ms."
   "210.inline" "Extract multiline callbacks in tests too."})

(def ^{:stratum 0} ^:private format-block behavior/format-behavior-addendum)

(def ^{:stratum 0} ^:private runtime-line "[310.runtime] Use the project at ≥100 ms.")

(def ^{:stratum 0} ^:private inline-line "[210.inline] Extract multiline callbacks in tests too.")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private pins (update-vals approved hash/content-hash))

(def ^{:stratum 1} ^:private exact (format-block [inline-line runtime-line]))

(defn- ^{:stratum 1} assemble [texts cap]
  (coverage/assemble format-block cap (update-vals approved hash/content-hash) texts ["Optional context"]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-whole-block-budget
  (let [fit (assemble approved (count exact))
        overflow (assemble approved (dec (count exact)))]
    (is (= exact (:addendum fit)))
    (is (true? (get-in fit [:receipt :covered?])))
    (is (= :budget-exhausted (:refusal overflow)))
    (is (nil? (:addendum overflow)))
    (is (= (count exact) (get-in overflow [:receipt :chars])))))

(deftest ^{:stratum 2} test-missing-and-mutated-clauses
  (doseq [changed [(dissoc approved "310.runtime")
                   (assoc approved "310.runtime" "Use the project at >100 ms.")
                   (assoc approved "210.inline" "Extract multiline callbacks.")]]
    (is (= :missing-obligation (:refusal (assemble changed (count exact))))))
  (let [duplicated (str exact "3. " runtime-line "\n")
        receipt (coverage/assess pins duplicated (count duplicated))]
    (is (= #{"310.runtime"} (:missing receipt))))
  (let [extra (assoc approved "new" "Extra")
        refusal (assemble extra Long/MAX_VALUE)]
    (is (= :unreviewed-obligation (:refusal refusal)))
    (is (false? (get-in refusal [:receipt :covered?])))))

(deftest ^{:stratum 2} test-empty-and-optional-lines
  (let [id-only (str exact "3. [310.runtime]\n")
        extra (format-block [inline-line runtime-line "Optional context"])]
    (is (= #{"310.runtime"} (:missing (coverage/assess pins id-only (count id-only)))))
    (is (= extra (:addendum (assemble approved (count extra)))))
    (is (= exact (:addendum (assemble approved (dec (count extra))))))
    (is (:covered? (coverage/assess {} nil 0)))
    (is (= (set (keys pins)) (:missing (coverage/assess pins nil (count exact)))))))

(deftest ^{:stratum 2} test-altered-rendering
  (doseq [extra ["  2. [310.runtime] Changed threshold."
                 "  Except tests." "Except tests." "3. [310.runtime]Changed"
                 "3. [999.other] Extra." "3.  [310.runtime] Changed" "3. Except tests."]]
    (let [block (str exact extra "\n")
          receipt (coverage/assess pins block (count block))
          result (coverage/assemble (constantly block) (count block) pins approved [])]
      (is (false? (:covered? receipt)) extra)
      (is (nil? (:addendum result)) extra))))

(deftest ^{:stratum 2} test-renderer-loss
  (let [broken (constantly (format-block [runtime-line]))
        result (coverage/assemble broken (count exact) pins approved [])]
    (is (= #{"210.inline"} (get-in result [:receipt :missing])))
    (is (nil? (:addendum result)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (assemble approved (count exact)))
