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
(ns ai.miniforge.phase.file-context-config-load-integration-test
  "config/phase/file-context.edn is read and checked when
   `ai.miniforge.phase.file-context-config` loads. Loading that namespace
   again takes over 100 ms, so these run with the integration tests."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.phase.file-context-config :as file-context-config]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reload!
  "Load `ai.miniforge.phase.file-context-config` again, as at startup."
  []
  (require 'ai.miniforge.phase.file-context-config :reload))

(defn- ^{:stratum 0} shipped
  "The limits the shipped file-context.edn sets."
  []
  (file-context-config/configured-limits
   (config/load-config-resource file-context-config/config-path)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-limits-are-read-when-the-namespace-loads
  (testing "given limits of 2 files and 3 lines as the namespace loads → limits holds them"
    (try
      (with-redefs [config/load-config-resource
                    (constantly {:file-context/max-files 2
                                 :file-context/max-lines-per-file 3})]
        (reload!))
      (is (= {:max-files 2 :max-lines-per-file 3} file-context-config/limits))
      (finally (reload!))))
  (testing "given a reload from the shipped file → its values again"
    (is (= (shipped) file-context-config/limits)))
  (testing "given a bad limit as the namespace loads → loading throws"
    (try
      (with-redefs [config/load-config-resource
                    (constantly {:file-context/max-files 0})]
        (is (thrown? Exception (reload!))))
      (finally (reload!)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
