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
(ns ai.miniforge.gate.git-change-config-test
  "The deadline of a gate's commands that read the change comes from
   config/gate/git-change.edn, with a fallback only for a missing key."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.git-change-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private timeout-key :gate/git-timeout-ms)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-configured-deadline-is-used-test
  (testing "given a value in the config → it is the deadline"
    (is (= 1234 (sut/configured-timeout-ms {timeout-key 1234}))))
  (testing "given the shipped file → its value is the one loaded"
    (is (= (get (config/load-config-resource sut/config-path) timeout-key) sut/timeout-ms))))

(deftest ^{:stratum 1} the-deadline-is-read-when-the-namespace-loads-test
  (testing "given a config resource holding 777 when the namespace loads → timeout-ms is 777"
    (try
      (with-redefs [config/load-config-resource (constantly {timeout-key 777})]
        (require 'ai.miniforge.gate.git-change-config :reload))
      (is (= 777 sut/timeout-ms))
      (finally
        (require 'ai.miniforge.gate.git-change-config :reload)))
    (is (= (get (config/load-config-resource sut/config-path) timeout-key) sut/timeout-ms)
        "loaded again from the shipped file")))

(deftest ^{:stratum 1} a-missing-key-falls-back-and-a-bad-value-throws-test
  (testing "given no key → the fallback"
    (is (= sut/default-timeout-ms (sut/configured-timeout-ms {}))))
  (testing "given a value that is not a whole number of milliseconds from 1 to Integer/MAX_VALUE → it throws"
    (doseq [bad [0 -1 (inc Integer/MAX_VALUE) 1.5 "60000" nil]]
      (is (thrown? Exception (sut/configured-timeout-ms {timeout-key bad})) (pr-str bad)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
