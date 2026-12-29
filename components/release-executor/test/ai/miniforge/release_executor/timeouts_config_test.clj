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
(ns ai.miniforge.release-executor.timeouts-config-test
  "The release executor's git and gh deadlines come from
   config/release-executor/timeouts.edn, with a fallback only for a
   missing key."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.shell :as shell]
   [ai.miniforge.release-executor.timeouts-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private call-key :release-executor/default-timeout-ms)

(def ^{:stratum 0} ^:private listing-key :release-executor/config-list-timeout-ms)

(def ^{:stratum 0} ^:private margin-key :release-executor/pr-created-margin-ms)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private shipped-margin
  "The PR creation margin timeouts.edn ships with."
  {margin-key (* 5 60 1000)})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-configured-deadlines-are-used
  (testing "given both deadlines in the config → those deadlines"
    (is (= (merge shipped-margin {call-key 1234 listing-key 56})
           (sut/configured-timeouts {call-key 1234 listing-key 56}))))
  (testing "given the shipped file → its values are the ones loaded"
    (is (= (config/load-config-resource sut/config-path) sut/timeouts)))
  (testing "given the loaded config → shell's call deadline and git's listing deadline are its values"
    (is (= (get sut/timeouts call-key) shell/default-timeout-ms))
    (is (= (get sut/timeouts listing-key) git/config-list-timeout-ms))))

(deftest ^{:stratum 2} test-a-missing-key-falls-back-and-a-bad-value-throws
  (testing "given no keys → the shipped values"
    (is (= (merge shipped-margin {call-key (* 5 60 1000) listing-key (* 30 1000)}) (sut/configured-timeouts {}))))
  (testing "given one key → the other falls back on its own"
    (is (= (merge shipped-margin {call-key 9 listing-key (* 30 1000)}) (sut/configured-timeouts {call-key 9})))
    (is (= (merge shipped-margin {call-key (* 5 60 1000) listing-key 9}) (sut/configured-timeouts {listing-key 9}))))
  (testing "given a deadline that is not a positive whole number of milliseconds → it is refused"
    (doseq [k [call-key listing-key margin-key]
            bad [0 -1 1.5 "30000" nil]]
      (is (thrown? Exception (sut/configured-timeouts {k bad})) (pr-str k bad)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
