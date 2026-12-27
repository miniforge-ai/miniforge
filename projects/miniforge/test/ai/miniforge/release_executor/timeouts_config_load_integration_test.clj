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
(ns ai.miniforge.release-executor.timeouts-config-load-integration-test
  "The release executor reads its deadlines when its namespaces load: a
   new value in timeouts.edn reaches shell's call deadline and git's
   listing deadline, and a bad one stops the load. Project tests: they
   reload namespaces, which takes longer than a brick test may."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.shell :as shell]
   [ai.miniforge.release-executor.timeouts-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private loaded-namespaces
  "The namespaces whose deadlines are read at load, in load order."
  ['ai.miniforge.release-executor.timeouts-config
   'ai.miniforge.release-executor.shell
   'ai.miniforge.release-executor.git])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reload!
  "Reload `loaded-namespaces`, with `config/load-config-resource` returning
   `config` when one is given."
  ([] (doseq [n loaded-namespaces] (require n :reload)))
  ([config]
   (with-redefs [config/load-config-resource (constantly config)]
     (reload!))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-deadlines-are-read-when-the-namespaces-load
  (testing "given timeouts.edn with new values → shell and git use them"
    (try
      (reload! {:release-executor/default-timeout-ms 777
                :release-executor/config-list-timeout-ms 55})
      (is (= 777 shell/default-timeout-ms))
      (is (= 55 git/config-list-timeout-ms))
      (finally (reload!))))
  (testing "given the shipped file again → the shipped values"
    (is (= (* 5 60 1000) shell/default-timeout-ms))
    (is (= (* 30 1000) git/config-list-timeout-ms))))

(deftest ^{:stratum 2} test-a-bad-deadline-stops-the-namespace-loading
  (testing "given a deadline of 0 → loading the namespace throws"
    (try
      (is (thrown? Exception (reload! {:release-executor/config-list-timeout-ms 0})))
      (finally (reload!))))
  (testing "given the shipped file again → the namespace holds its values"
    (is (= (config/load-config-resource sut/config-path) sut/timeouts))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
