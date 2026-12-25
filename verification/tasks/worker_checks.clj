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
(ns worker-checks
  "Replay the worker regressions in the credential-free Linux worker."
  (:require [ai.miniforge.cli.catalog.execution-test]
            [ai.miniforge.pr-lifecycle.fix-loop-head-test]
            [ai.miniforge.pr-lifecycle.fix-loop-test]
            [ai.miniforge.release-executor.git-env-test]
            [ai.miniforge.mcp-context-server.context-confinement-test]
            [ai.miniforge.policy-pack.glob-test]
            [clojure.test :as test]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} suites
  "Check interruption, real Git operations, Unicode paths and search."
  '[ai.miniforge.cli.catalog.execution-test
    ai.miniforge.pr-lifecycle.fix-loop-head-test
    ai.miniforge.pr-lifecycle.fix-loop-test
    ai.miniforge.release-executor.git-env-test
    ai.miniforge.policy-pack.glob-test
    ai.miniforge.mcp-context-server.context-confinement-test])

(let [summary (apply test/run-tests suites)]
  (shutdown-agents)
  (System/exit (if (and (pos? (:test summary)) (test/successful? summary)) 0 1)))
