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
(ns ai.miniforge.release-executor.pr-body-test
  "Tests for PR body update: sandbox/edit-pr-body! command generation.
   The step-update-pr-body tests are in step-update-pr-body-test."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.string]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.release-executor.sandbox :as sandbox]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Mock executor
;; ============================================================================
(defn- ^{:stratum 0} create-mock-executor
  "Create a mock executor that records commands and returns configurable results."
  [& {:keys [responses default-response]
      :or {responses {}
           default-response {:exit-code 0 :stdout "" :stderr ""}}}]
  (let [commands (atom [])]
    [(reify
       dag/TaskExecutor
       (executor-type [_] :mock)
       (available? [_] (dag/ok {:available? true}))
       (acquire-environment! [_ _ _] (dag/ok {:environment-id "mock-env"}))
       (execute! [_ _env-id command _opts]
         (swap! commands conj command)
         (let [response (or (some (fn [[substr resp]]
                                    (when (clojure.string/includes? (str command) substr)
                                      resp))
                                  responses)
                            default-response)]
           (dag/ok response)))
       (copy-to! [_ _ _ _] (dag/ok {}))
       (copy-from! [_ _ _ _] (dag/ok {}))
       (release-environment! [_ _] (dag/ok {:released? true}))
       (environment-status [_ _] (dag/ok {:status :running})))
     commands]))

;------------------------------------------------------------------------------ Layer 1

;; ============================================================================
;; sandbox/edit-pr-body! — command generation
;; ============================================================================
(deftest ^{:stratum 1} edit-pr-body-generates-gh-pr-edit-command-test
  (testing "edit-pr-body! calls gh pr edit with pr number and body"
    (let [[exec cmds] (create-mock-executor)
          _result (sandbox/edit-pr-body! exec "env-1" 42 "## Summary\nNew body")]
      (is (= 1 (count @cmds)))
      (let [cmd (first @cmds)]
        (is (clojure.string/includes? cmd "gh pr edit 42"))
        (is (clojure.string/includes? cmd "--body"))
        (is (clojure.string/includes? cmd "## Summary"))))))

(deftest ^{:stratum 1} edit-pr-body-escapes-single-quotes-test
  (testing "edit-pr-body! escapes single quotes in body"
    (let [[exec cmds] (create-mock-executor)
          _result (sandbox/edit-pr-body! exec "env-1" 10 "it's a test")
          cmd (first @cmds)]
      (is (clojure.string/includes? cmd "it'\\''s a test")))))

(deftest ^{:stratum 1} edit-pr-body-handles-nil-body-test
  (testing "edit-pr-body! treats nil body as empty string"
    (let [[exec cmds] (create-mock-executor)
          _result (sandbox/edit-pr-body! exec "env-1" 5 nil)
          cmd (first @cmds)]
      (is (clojure.string/includes? cmd "gh pr edit 5"))
      (is (clojure.string/includes? cmd "--body")))))

(deftest ^{:stratum 1} edit-pr-body-forwards-exec-opts-test
  (testing "edit-pr-body! accepts optional exec-opts (e.g. :env for GH_TOKEN)"
    (let [[exec cmds] (create-mock-executor)]
      ;; Should not throw — opts are forwarded to exec!
      (sandbox/edit-pr-body! exec "env-1" 7 "body" {:env {"GH_TOKEN" "tok"}})
      (is (= 1 (count @cmds))))))

(deftest ^{:stratum 1} edit-pr-body-returns-success-on-zero-exit-test
  (testing "edit-pr-body! returns success when executor exits 0"
    (let [[exec _cmds] (create-mock-executor)
          result (sandbox/edit-pr-body! exec "env-1" 1 "body")]
      (is (:success? result)))))

(deftest ^{:stratum 1} edit-pr-body-returns-failure-on-nonzero-exit-test
  (testing "edit-pr-body! returns failure when executor exits non-zero"
    (let [[exec _cmds] (create-mock-executor
                         :responses {"gh pr edit" {:exit-code 1
                                                   :stdout ""
                                                   :stderr "HTTP 403"}})
          result (sandbox/edit-pr-body! exec "env-1" 1 "body")]
      (is (not (:success? result)))
      (is (some? (:error result))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.pr-body-test)
  :leave-this-here)
