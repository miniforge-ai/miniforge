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
(ns ai.miniforge.gate.format-test
  "Tests for the format gate: it formats nothing, and its canonical
   `response/success` result reads as passed in the gate verdict and the
   phase envelope (#2376)."
  (:require
   [ai.miniforge.gate.format :as format-gate]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.response.interface :as response]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.schema.interface :as schema]))

(use-fixtures :once (schema/instrument-fixture 'ai.miniforge.gate.interface))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} changed-file-artifact
  "An implement artifact naming one changed Clojure file."
  {:code/files [{:path "src/foo.clj"}]})

(deftest ^{:stratum 0} passing-format-gate-allows-the-phase-envelope
  (testing "the phase envelope reads check-format's result as passed (#2376):
            the CLI printed `Gate :format passed`, then denied the phase"
    (let [checks (gate/check-gates [:format] {:code/files []} {})
          envelope (gate/gates->envelope checks false)]
      (is (:passed? checks))
      (is (= :allow (:envelope/decision envelope)))
      (is (empty? (:envelope/reasons envelope))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} check-format-returns-canonical-success
  (testing "check-format returns response/success and gate/passed? accepts it"
    (let [result (format-gate/check-format changed-file-artifact {})]
      (is (response/success? result)
          "check-format must return the canonical response/success shape")
      (is (gate/passed? (assoc result :gate :format))
          "gate/passed? must accept the canonical shape returned by check-format"))))

(deftest ^{:stratum 1} test-format-gate-formats-nothing
  (testing "given a changed file → the check reports no output and the gate has no repair to run"
    (is (= {} (:output (format-gate/check-format changed-file-artifact {}))))
    (is (nil? (:repair (gate/get-gate :format))))))
