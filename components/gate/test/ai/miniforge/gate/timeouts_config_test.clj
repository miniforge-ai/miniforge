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
(ns ai.miniforge.gate.timeouts-config-test
  "The gates' deadlines come only from config/gate/timeouts.edn: a missing
   key or a bad value is refused."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.timeouts-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private valid
  "A timeouts.edn every key of which `Timeouts` takes, each at its least."
  {:gate/capsule-read-timeout-ms 1 :gate/git-timeout-ms 1 :gate/cleanup-timeout-ms 1})

(def ^{:stratum 0} ^:private run-bounded-keys
  "The deadlines `subprocess/run-bounded` turns into nanoseconds."
  [:gate/git-timeout-ms :gate/cleanup-timeout-ms])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-shipped-deadlines-are-the-ones-loaded
  (testing "given the shipped file → its values, checked, are the ones loaded"
    (is (= (config/load-config-resource sut/config-path) sut/timeouts))
    (is (every? pos-int? (map sut/timeouts (keys valid))))))

(deftest ^{:stratum 1} test-a-missing-key-or-a-bad-value-is-refused
  (testing "given every key at its least, or a run-bounded deadline at Integer/MAX_VALUE → taken"
    (is (= valid (sut/configured-timeouts valid)))
    (doseq [k run-bounded-keys]
      (is (= Integer/MAX_VALUE (get (sut/configured-timeouts (assoc valid k Integer/MAX_VALUE)) k)) (str k))))
  (testing "given one key left out → refused"
    (doseq [k (keys valid)]
      (is (thrown? Exception (sut/configured-timeouts (dissoc valid k))) (str k))))
  (testing "given one deadline that is not a positive whole number of milliseconds → refused"
    (doseq [k   (keys valid)
            bad [0 -1 1.5 "60000" nil]]
      (is (thrown? Exception (sut/configured-timeouts (assoc valid k bad))) (pr-str k bad))))
  (testing "given a run-bounded deadline past Integer/MAX_VALUE → refused"
    (doseq [k run-bounded-keys]
      (is (thrown? Exception (sut/configured-timeouts (assoc valid k (inc Integer/MAX_VALUE)))) (str k)))))
