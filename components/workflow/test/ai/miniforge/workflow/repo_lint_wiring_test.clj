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
(ns ai.miniforge.workflow.repo-lint-wiring-test
  "The canonical SDLC workflow, which dogfood runs, declares its own implement
   gates, replacing the phase default's. It must keep :repo-lint, the gate
   that runs a repository's declared pre-commit lint on hook-free task
   commits, so an over-budget file is denied before verify (dogfood
   finding 56)."
  (:require [ai.miniforge.workflow.loader :as loader]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} canonical-sdlc-implement-runs-repo-lint-test
  (testing "the canonical SDLC implement phase gates on the repo's declared linters"
    (let [pipeline  (:workflow/pipeline (loader/load-from-resource :canonical-sdlc "2.0.0"))
          implement (first (filter #(= :implement (:phase %)) pipeline))]
      (is (some #{:repo-lint} (:gates implement))))))
