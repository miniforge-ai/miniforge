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
(ns dogfood-run-spec-test
  "`bb dogfood` reads its run flags with a copy of how `miniforge run` reads
   its command line, since the task does not load the CLI. This test loads
   the CLI and fails when the copy differs from the `run` entry of its
   dispatch table. It runs on the JVM, which has the CLI on the classpath."
  (:require
   [ai.miniforge.cli.main :as main]
   [clojure.test :refer [deftest is testing]]
   [dogfood-command :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-command-words
  "The words that select the `run` entry in the CLI's dispatch table."
  ["run"])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-run-flags-are-read-as-miniforge-run-reads-them
  (testing "given the CLI's run entry → the copy has its option spec and positional arguments"
    (let [run-entry (first (filter #(= run-command-words (:cmds %)) main/dispatch-table))]
      (is (some? run-entry))
      (is (= (select-keys run-entry [:spec :args->opts])
             @#'sut/run-parse-opts)))))
