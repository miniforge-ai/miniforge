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
(ns ai.miniforge.pr-lifecycle.bounded-git-config-test
  "The fix path's local git deadline comes from
   config/pr-lifecycle/bounded-git.edn, with a fallback only for a missing
   key."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.pr-lifecycle.bounded-git-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private timeout-key :pr-lifecycle/local-git-timeout-ms)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-configured-deadline-is-used-test
  (testing "a value in the config is the deadline"
    (is (= 1234 (sut/configured-timeout-ms {timeout-key 1234}))))
  (testing "the shipped file's value is the one loaded"
    (is (= (get (config/load-config-resource sut/config-path) timeout-key) sut/timeout-ms))))

(deftest ^{:stratum 1} the-deadline-is-read-when-the-namespace-loads-test
  (testing "timeout-ms is the value the config resource holds when the namespace loads"
    (try
      (with-redefs [config/load-config-resource (constantly {timeout-key 777})]
        (require 'ai.miniforge.pr-lifecycle.bounded-git-config :reload))
      (is (= 777 sut/timeout-ms))
      (finally
        (require 'ai.miniforge.pr-lifecycle.bounded-git-config :reload)))
    (is (= (get (config/load-config-resource sut/config-path) timeout-key) sut/timeout-ms)
        "loaded again from the shipped file")))

(deftest ^{:stratum 1} a-missing-key-falls-back-and-a-bad-value-throws-test
  (testing "no key: the fallback"
    (is (= sut/default-timeout-ms (sut/configured-timeout-ms {}))))
  (testing "a value that is not a positive whole number of milliseconds is refused"
    (doseq [bad [0 -1 1.5 "60000" nil]]
      (is (thrown? Exception (sut/configured-timeout-ms {timeout-key bad})) (pr-str bad)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
