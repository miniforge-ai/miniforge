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
(ns ai.miniforge.agent.reviewer.criteria-evidence-test-support
  "A change to check criteria evidence against: a source file, its test and
   a doc, with the names the change defines anew.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} source-path "components/x/src/ai/x/core.clj")

(def ^{:stratum 0} unchanged-path "components/y/src/ai/y/main.clj")

(def ^{:stratum 0} test-path "components/x/test/ai/x/core_test.clj")

(def ^{:stratum 0} doc-path "docs/x.md")

(def ^{:stratum 0} new-fn "run-checks")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} changed
  {source-path (str "(ns ai.x.core)\n\n"
                    "(defn- ^{:stratum 0} run-checks [ctx]\n  (check/all ctx))\n\n"
                    "(defn run! [ctx]\n  (run-checks\n    ctx\n    :strict))\n")
   test-path   "(ns ai.x.core-test)\n\n(deftest run-checks-test\n  (is (core/run! {})))\n"
   doc-path    "# X\n"})

(def ^{:stratum 1} new-names #{new-fn "run!"})
