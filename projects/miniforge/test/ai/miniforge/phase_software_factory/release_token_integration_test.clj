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
(ns ai.miniforge.phase-software-factory.release-token-integration-test
  "The release phase's enter hands a refused GitHub token to the release
   executor, whose scope step decides by origin's host whether the release
   fails. A project test: running the phase's enter on a temp git worktree
   takes over 100 ms."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   ;; Loaded for the release phase's interceptor.
   [ai.miniforge.phase-software-factory.release]
   [ai.miniforge.phase-software-factory.release-test-support
    :refer [with-unconfigured-codex with-no-host-token with-test-worktree create-base-context]]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.release-executor.interface :as release-executor]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-refused-github-token-reaches-the-executor-as-its-anomaly
  (testing "given a PR-enabled release whose token is refused → prepare-release gets
            the :release/invalid-token anomaly as :github-token"
    (with-test-worktree
      (fn [worktree]
        (let [given (atom [])]
          (with-redefs [release-executor/prepare-release (fn [_ws exec-context _opts]
                                                           (swap! given conj (:github-token exec-context))
                                                           {:success? true})]
            ((:enter (phase/get-phase-interceptor {:phase :release}))
             (assoc (create-base-context worktree)
                    :phase-config {:phase :release}
                    :execution/opts {:github-token false}))
            (is (= [:release/invalid-token] (map #(get-in % [:anomaly/data :type]) @given)))))))))

(use-fixtures :each with-unconfigured-codex with-no-host-token)

(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.release-token-integration-test))
