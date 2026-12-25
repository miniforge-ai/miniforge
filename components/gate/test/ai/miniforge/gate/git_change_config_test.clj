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
  "The deadline of a gate's commands that read the change, and the bound
   on its cleanup commands, come from config/gate/git-change.edn, with a
   fallback only for a missing key."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.git-change-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private timeout-key :gate/git-timeout-ms)

(def ^{:stratum 0} ^:private cleanup-key :gate/cleanup-timeout-ms)

(def ^{:stratum 0} ^:private configured-value
  "A value no default has, so the tests see where it came from."
  1234)

(def ^{:stratum 0} ^:private loaded
  "What the stand-in config resource holds: a different value per key, so
   the tests see which key each bound was read from."
  {:gate/git-timeout-ms 777 :gate/cleanup-timeout-ms 888})

(def ^{:stratum 0} ^:private fallbacks
  "Each key and its fallback."
  [[:gate/git-timeout-ms sut/default-timeout-ms]
   [:gate/cleanup-timeout-ms sut/default-cleanup-timeout-ms]])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-configured-deadline-is-used
  (testing "given a value for each key in the config → it is that bound"
    (doseq [[k] fallbacks]
      (is (= configured-value (sut/configured-ms {k configured-value} k)) (str k))))
  (testing "given the shipped file → its values are the ones loaded"
    (let [shipped (config/load-config-resource sut/config-path)]
      (is (= (get shipped timeout-key) sut/timeout-ms))
      (is (= (get shipped cleanup-key) sut/cleanup-timeout-ms)))))

(deftest ^{:stratum 1} test-the-deadline-is-read-when-the-namespace-loads
  (testing "given a config resource holding 777 and 888 when the namespace loads → the deadline is 777 and the cleanup bound 888"
    (try
      (with-redefs [config/load-config-resource (constantly loaded)]
        (require 'ai.miniforge.gate.git-change-config :reload))
      (is (= (get loaded timeout-key) sut/timeout-ms))
      (is (= (get loaded cleanup-key) sut/cleanup-timeout-ms))
      (finally
        (require 'ai.miniforge.gate.git-change-config :reload)))
    (is (= (get (config/load-config-resource sut/config-path) timeout-key) sut/timeout-ms)
        "loaded again from the shipped file")))

(deftest ^{:stratum 1} test-a-missing-key-falls-back-and-a-bad-value-throws
  (testing "given no key → the fallback"
    (doseq [[k fallback] fallbacks]
      (is (= fallback (sut/configured-ms {} k)) (str k))))
  (testing "given a value that is not a whole number of milliseconds from 1 to Integer/MAX_VALUE → it throws"
    (doseq [[k] fallbacks
            bad [0 -1 (inc Integer/MAX_VALUE) 1.5 "60000" nil]]
      (is (thrown? Exception (sut/configured-ms {k bad} k)) (pr-str k bad)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
