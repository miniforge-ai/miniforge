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
(ns ai.miniforge.release-executor.step-update-pr-body-test
  "Tests for pipeline/step-update-pr-body, including the releaser-agent
   path (core/step-generate-metadata, then step-update-pr-body). Split
   from pr-body-test so neither file is over the stratum layer budget; the
   mock executor is core-sandbox-test's, the same as pr-body-test's."
  (:require
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.core-sandbox-test :refer [create-mock-executor]]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.review-fixtures :as fixtures]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [clojure.string]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; pipeline/step-update-pr-body — pipeline step
;; ============================================================================
(defn- ^{:stratum 0} make-state
  "Build a minimal pipeline state for step-update-pr-body."
  [overrides]
  (let [[exec _cmds] (create-mock-executor)]
    (merge {:create-pr? true
            :pr-number 42
            :pr-url "https://github.com/org/repo/pull/42"
            :branch "feat/test"
            :executor exec
            :environment-id "env-1"
            :release-meta {:release/pr-title "feat: test"
                           :release/pr-description "## Summary\nChange"
                           :release/pr-body "## Summary\nChange"
                           :release/commit-message "feat: test"}}
           overrides)))

(defn- ^{:stratum 0} agent-release-output
  "A release artifact as the releaser agent returns it, with the keys its
   ReleaseArtifact schema requires. Neither that schema nor the agent's
   prompt names :release/pr-body."
  [pr-description]
  {:release/id             (random-uuid)
   :release/branch-name    "feat/test"
   :release/commit-message "feat: test"
   :release/pr-title       "feat: test"
   :release/pr-description pr-description})

(defn- ^{:stratum 0} releaser-returning
  "A releaser whose agent call succeeds with `output`."
  [output]
  {:invoke-fn (fn [_context _input] {:status :success :output output})})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} step-update-pr-body-skips-on-failure-test
  (testing "step-update-pr-body passes through failed state unchanged"
    (let [state (assoc (make-state {}) :failure {:type :prior-failure})]
      (is (= state (pipeline/step-update-pr-body state))))))

(deftest ^{:stratum 1} step-update-pr-body-skips-when-no-create-pr-test
  (testing "step-update-pr-body returns state when :create-pr? is false"
    (let [state (make-state {:create-pr? false})]
      (is (= state (pipeline/step-update-pr-body state))))))

(deftest ^{:stratum 1} step-update-pr-body-skips-when-no-pr-number-test
  (testing "step-update-pr-body returns state when :pr-number is nil"
    (let [state (make-state {:pr-number nil})]
      (is (= state (pipeline/step-update-pr-body state))))))

(defn- ^{:stratum 1} degraded-body-state
  "A pipeline state whose agent body is degraded (blank), so
   step-update-pr-body fires and posts the fallback render."
  [overrides]
  (make-state (merge {:release-meta {:release/pr-title "feat: test"
                                     :release/pr-description "## Summary\nChange"
                                     :release/pr-body ""}}
                     overrides)))

(defn- ^{:stratum 1} agent-release-state
  "A pipeline state with no release metadata yet, whose releaser agent returns
   a description and no body, and whose workflow carries `review`."
  [pr-description review]
  (make-state {:release-meta  nil
               :releaser      (releaser-returning (agent-release-output pr-description))
               ;; invoke-releaser calls the agent only when a backend is set
               :context       {:llm-backend :stub-backend}
               :workflow-data {:review-artifacts [review]}}))

(deftest ^{:stratum 1} step-update-pr-body-skips-when-body-present-test
  (testing "given release metadata that already carries a :release/pr-body →
            step-update-pr-body never calls edit-pr-body! (fallback metadata
            sets one; the releaser agent is not asked for one, so its PRs get
            the fallback render)"
    (let [called (atom false)]
      (with-redefs [sandbox/edit-pr-body!
                    (fn [& _args] (reset! called true) {:success? true})]
        ;; make-state's default release-meta carries a real pr-body
        (pipeline/step-update-pr-body (make-state {}))
        (is (not @called) "present agent body → step skips, body preserved")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} step-update-pr-body-calls-edit-pr-body-test
  (testing "with a DEGRADED agent body, step-update-pr-body posts the
            fallback-rendered body via sandbox/edit-pr-body! and returns state"
    (let [called (atom false)
          seen-body (atom nil)]
      (with-redefs [sandbox/edit-pr-body!
                    (fn [_exec _env-id pr-number body _repository _opts]
                      (reset! called true)
                      (reset! seen-body body)
                      (is (= 42 pr-number))
                      {:success? true})]
        (let [state (degraded-body-state {})
              result (pipeline/step-update-pr-body state)]
          (is @called "edit-pr-body! fires only when the agent body is degraded")
          (is (clojure.string/includes? @seen-body "## Summary")
              "posts the structured fallback render, not the empty agent body")
          ;; step-update-pr-body returns state (not the edit result)
          (is (= (:pr-number state) (:pr-number result)))
          (is (not (contains? result :failure))))))))

(deftest ^{:stratum 2} step-update-pr-body-records-out-of-scope-findings-test
  (testing "given a degraded agent body and a review with a known issue and a
            blocking finding on an unchanged file → the posted body lists both"
    (let [seen-body (atom nil)]
      (with-redefs [sandbox/edit-pr-body!
                    (fn [_exec _env-id _pr-number body _repository _opts]
                      (reset! seen-body body)
                      {:success? true})]
        (pipeline/step-update-pr-body
         (degraded-body-state
          {:workflow-data
           {:review-artifacts
            [{:review/decision :approved
              :review/warnings ["prefer a named constant"]
              :review/out-of-scope-observations
              [(fixtures/blocking-finding "src/caller.clj" 3 "calls the old arity")]}]}}))
        (is (clojure.string/includes? @seen-body "## Review"))
        (is (clojure.string/includes? @seen-body "- prefer a named constant"))
        (is (clojure.string/includes? @seen-body "### Blocking findings in unchanged files"))
        (is (clojure.string/includes? @seen-body "- `src/caller.clj:3` — calls the old arity"))))))

(deftest ^{:stratum 2} agent-written-body-records-review-findings-test
  (testing "given the releaser agent's own output and a review with a blocking
            finding on an unchanged file → the posted body keeps the agent's
            summary and lists the finding"
    (let [seen-body     (atom nil)
          agent-summary "## Summary\n- agent summary"]
      (with-redefs [sandbox/edit-pr-body!
                    (fn [_exec _env-id _pr-number body _repository _opts]
                      (reset! seen-body body)
                      {:success? true})]
        (-> (agent-release-state
             agent-summary
             {:review/decision :approved
              :review/out-of-scope-observations
              [(fixtures/blocking-finding "src/caller.clj" 3 "calls the old arity")]})
            core/step-generate-metadata
            pipeline/step-update-pr-body)
        (let [body (str @seen-body)]
          (is (some? @seen-body) "the agent's PR is given the fallback render")
          (is (clojure.string/includes? body agent-summary))
          (is (clojure.string/includes? body "### Blocking findings in unchanged files"))
          (is (clojure.string/includes? body "- `src/caller.clj:3` — calls the old arity")))))))

(deftest ^{:stratum 2} step-update-pr-body-survives-exception-test
  (testing "step-update-pr-body catches exceptions and returns state (non-fatal)"
    (with-redefs [sandbox/edit-pr-body!
                  (fn [& _args]
                    (throw (ex-info "Network error" {})))]
      ;; degraded body so the step actually reaches edit-pr-body! and the catch
      (let [state (degraded-body-state {})
            result (pipeline/step-update-pr-body state)]
        ;; Non-fatal — no :failure key
        (is (not (contains? result :failure)))))))

(deftest ^{:stratum 2} test-the-pr-body-update-carries-the-token-env
  (testing "given a github-token → step-update-pr-body passes gh-exec-opts' env:
            GH_TOKEN, and GH_REPO set empty"
    (let [seen-opts (atom nil)]
      (with-redefs [sandbox/edit-pr-body!
                    (fn [_exec _env-id _pr-number _body _repository opts]
                      (reset! seen-opts opts)
                      {:success? true})]
        (let [state (degraded-body-state {:github-token "my-token"})]
          (pipeline/step-update-pr-body state)
          (is (= {"GH_TOKEN" "my-token" "GH_REPO" ""} (:env @seen-opts))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.step-update-pr-body-test)
  :leave-this-here)
