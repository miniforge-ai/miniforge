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
(ns ai.miniforge.pr-lifecycle.merge-test
  "Unit tests for merge policy and readiness evaluation.

   Tests merge policy defaults, merge methods, and readiness evaluation
   with mocked GitHub CLI responses."
  (:require
   [clojure.test :refer [deftest testing is are]]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.branch-rebase :as branch-rebase]
   [ai.miniforge.pr-lifecycle.conflict-resolution :as conflict-resolution]
   [ai.miniforge.pr-lifecycle.merge :as merge]
   [ai.miniforge.pr-lifecycle.merge-readiness :as readiness]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Merge Methods
(deftest ^{:stratum 0} merge-methods-test
  (testing "All merge methods are defined"
    (is (= 3 (count merge/merge-methods)))
    (are [method] (contains? merge/merge-methods method)
      :merge :squash :rebase)))

;------------------------------------------------------------------------------ Default Merge Policy
(deftest ^{:stratum 0} default-merge-policy-test
  (testing "Default policy has expected values"
    (let [policy merge/default-merge-policy]
      (is (= :squash (:method policy))
          "Default method should be squash")
      (is (true? (:require-ci-green? policy)))
      (is (true? (:require-approvals? policy)))
      (is (= 1 (:required-approvals policy)))
      (is (true? (:require-no-unresolved-threads? policy)))
      (is (true? (:require-branch-up-to-date? policy)))
      (is (true? (:delete-branch-after-merge? policy)))
      (is (true? (:auto-rebase-on-stale? policy))))))

;------------------------------------------------------------------------------ Merge Readiness Evaluation
(deftest ^{:stratum 0} evaluate-merge-readiness-all-green-test
  (testing "All checks passing yields ready"
    (with-redefs [merge/check-ci-status
                  (fn [_ _] (dag/ok {:ci-green? true}))
                  merge/check-review-status
                  (fn [_ _ _] (dag/ok {:approved? true}))
                  merge/check-branch-status
                  (fn [_ _] (dag/ok {:up-to-date? true}))
                  merge/check-unresolved-threads
                  (fn [_ _] (dag/ok {:has-unresolved? false}))]
      (let [result (merge/evaluate-merge-readiness
                     "/tmp" 123 merge/default-merge-policy)]
        (is (true? (:ready? result)))
        (is (empty? (:blocking result)))))))

(deftest ^{:stratum 0} evaluate-merge-readiness-ci-not-green-test
  (testing "CI not green blocks merge"
    (with-redefs [merge/check-ci-status
                  (fn [_ _] (dag/ok {:ci-green? false}))
                  merge/check-review-status
                  (fn [_ _ _] (dag/ok {:approved? true}))
                  merge/check-branch-status
                  (fn [_ _] (dag/ok {:up-to-date? true}))
                  merge/check-unresolved-threads
                  (fn [_ _] (dag/ok {:has-unresolved? false}))]
      (let [result (merge/evaluate-merge-readiness
                     "/tmp" 123 merge/default-merge-policy)]
        (is (false? (:ready? result)))
        (is (some #{:ci-not-green} (:blocking result)))))))

(deftest ^{:stratum 0} evaluate-merge-readiness-not-approved-test
  (testing "Missing approval blocks merge"
    (with-redefs [merge/check-ci-status
                  (fn [_ _] (dag/ok {:ci-green? true}))
                  merge/check-review-status
                  (fn [_ _ _] (dag/ok {:approved? false}))
                  merge/check-branch-status
                  (fn [_ _] (dag/ok {:up-to-date? true}))
                  merge/check-unresolved-threads
                  (fn [_ _] (dag/ok {:has-unresolved? false}))]
      (let [result (merge/evaluate-merge-readiness
                     "/tmp" 123 merge/default-merge-policy)]
        (is (false? (:ready? result)))
        (is (some #{:not-approved} (:blocking result)))))))

(deftest ^{:stratum 0} evaluate-merge-readiness-branch-stale-test
  (testing "Stale branch blocks merge"
    (with-redefs [merge/check-ci-status
                  (fn [_ _] (dag/ok {:ci-green? true}))
                  merge/check-review-status
                  (fn [_ _ _] (dag/ok {:approved? true}))
                  merge/check-branch-status
                  (fn [_ _] (dag/ok {:up-to-date? false}))
                  merge/check-unresolved-threads
                  (fn [_ _] (dag/ok {:has-unresolved? false}))]
      (let [result (merge/evaluate-merge-readiness
                     "/tmp" 123 merge/default-merge-policy)]
        (is (false? (:ready? result)))
        (is (some #{:branch-not-up-to-date} (:blocking result)))))))

(deftest ^{:stratum 0} evaluate-merge-readiness-unresolved-threads-test
  (testing "Unresolved threads block merge"
    (with-redefs [merge/check-ci-status
                  (fn [_ _] (dag/ok {:ci-green? true}))
                  merge/check-review-status
                  (fn [_ _ _] (dag/ok {:approved? true}))
                  merge/check-branch-status
                  (fn [_ _] (dag/ok {:up-to-date? true}))
                  merge/check-unresolved-threads
                  (fn [_ _] (dag/ok {:has-unresolved? true}))]
      (let [result (merge/evaluate-merge-readiness
                     "/tmp" 123 merge/default-merge-policy)]
        (is (false? (:ready? result)))
        (is (some #{:unresolved-threads} (:blocking result)))))))

(deftest ^{:stratum 0} check-ci-status-provider-results-test
  (testing "CI state is parsed while provider failures remain failures"
    (let [failure (dag/err :github-error "provider unavailable")]
      (are [run-result expected] (with-redefs [merge/run-gh-command
                                               (constantly run-result)]
                                   (= expected (merge/check-ci-status "/tmp" 123)))
        failure failure
        (dag/ok {:output "[{\"bucket\":\"fail\"}]"})
        (dag/ok {:ci-green? false})))))

(deftest ^{:stratum 0} evaluate-merge-readiness-multiple-blockers-test
  (testing "Multiple blocking conditions are all reported"
    (with-redefs [merge/check-ci-status
                  (fn [_ _] (dag/ok {:ci-green? false}))
                  merge/check-review-status
                  (fn [_ _ _] (dag/ok {:approved? false}))
                  merge/check-branch-status
                  (fn [_ _] (dag/ok {:up-to-date? false}))
                  merge/check-unresolved-threads
                  (fn [_ _] (dag/ok {:has-unresolved? true}))]
      (let [result (merge/evaluate-merge-readiness
                     "/tmp" 123 merge/default-merge-policy)]
        (is (false? (:ready? result)))
        (is (= 4 (count (:blocking result))))))))

(deftest ^{:stratum 0} evaluate-merge-readiness-relaxed-policy-test
  (testing "Relaxed policy skips disabled checks"
    (let [relaxed-policy {:method :squash
                          :require-ci-green? false
                          :require-approvals? false
                          :require-no-unresolved-threads? false
                          :require-branch-up-to-date? false}
          ;; With all checks disabled, nothing should block
          result (merge/evaluate-merge-readiness
                   "/tmp" 123 relaxed-policy)]
      (is (true? (:ready? result)))
      (is (empty? (:blocking result))))))

(deftest ^{:stratum 0} attempt-merge-not-ready-no-rebase-test
  (testing "Merge blocked without auto-rebase yields error"
    (with-redefs [readiness/evaluate
                  (fn [_ _ _ _] {:ready? false
                                :checks {}
                                :blocking [:ci-not-green]})
                  merge/read-pr-head (constantly (dag/err :head-unavailable "not read"))]
      (let [policy (assoc merge/default-merge-policy :auto-rebase-on-stale? false)
            context {:dag-id (random-uuid) :run-id (random-uuid)
                     :task-id (random-uuid) :pr-id 123}
            result (merge/attempt-merge "/tmp" 123 policy context)]
        (is (dag/err? result))))))

(deftest ^{:stratum 0} attempt-merge-refuses-a-head-that-moved-after-external-review
  (with-redefs [readiness/evaluate (constantly {:ready? true :checks {}})
                merge/read-pr-head (constantly (dag/ok {:pr/head-sha "new-head"}))]
    (let [result (merge/attempt-merge "/tmp" 123 merge/default-merge-policy
                                      {:expected-head-sha "reviewed-head"})]
      (is (dag/err? result))
      (is (= :head-changed (get-in result [:error :code]))))))

(deftest ^{:stratum 0} attempt-merge-preserves-head-read-errors
  (with-redefs [readiness/evaluate (constantly {:ready? true :checks {}})
                merge/read-pr-head (constantly (dag/err :head-unavailable "not read"))]
    (let [result (merge/attempt-merge "/tmp" 123 merge/default-merge-policy
                                     {:expected-head-sha "reviewed-head"})]
      (is (= :head-unavailable (get-in result [:error :code]))))))

;------------------------------------------------------------------------------ Stage 3d: conflict-resolution dispatch
(def ^{:stratum 0} ^:private conflicting-readiness
  "Readiness map shaped like evaluate-merge-readiness output where
   the branch check failed via CONFLICTING (DIRTY mergeStateStatus)."
  {:ready? false
   :checks {:branch (dag/ok {:up-to-date? false
                             :raw "{\"mergeable\":\"CONFLICTING\",\"mergeStateStatus\":\"DIRTY\"}"})}
   :blocking [:branch-not-up-to-date]})

(deftest ^{:stratum 0} pr-info-from-gh-rejects-malformed-json-test
  (testing "PR #805 review fix: pr-info-from-gh now parses gh's
            JSON output via Cheshire (the same parser
            github.clj / pr_poller.clj already use). When gh's
            output isn't valid JSON, return a structured
            :pr-info-invalid-json dag/err instead of silently
            returning nils. The previous regex parser would have
            quietly succeeded on partial matches and broken
            downstream — Cheshire fails loud."
    (with-redefs [merge/run-gh-command
                  (fn [_ _]
                    (dag/ok {:output "not actually json {{{"}))]
      (let [r (#'merge/pr-info-from-gh "/tmp" 123)]
        (is (dag/err? r))
        (is (= :pr-info-invalid-json (:code (:error r))))))))

(deftest ^{:stratum 0} pr-info-from-gh-parses-valid-json-test
  (testing "Happy path: well-formed gh JSON output parses into
            the {:pr/* ...} shape via Cheshire."
    (with-redefs [merge/run-gh-command
                  (fn [_ _]
                    (dag/ok {:output (str "{\"number\":42,"
                                          "\"headRefName\":\"feat/y\","
                                          "\"baseRefName\":\"develop\","
                                          "\"headRefOid\":\"sha-head\","
                                          "\"baseRefOid\":\"sha-base\"}")}))]
      (let [r (#'merge/pr-info-from-gh "/tmp" 42)]
        (is (dag/ok? r))
        (is (= "feat/y" (:pr/branch (:data r))))
        (is (= "develop" (:pr/base (:data r))))
        (is (= "sha-head" (:pr/head-sha (:data r))))
        (is (= "sha-base" (:pr/base-sha (:data r))))))))

(deftest ^{:stratum 0} fetch-pr-branch-reads-both-branches-test
  (testing "given GitHub's answer with both names → the head branch and its base"
    (with-redefs [merge/run-gh-command (constantly (dag/ok {:output "{\"headRefName\":\"feat/y\",\"baseRefName\":\"develop\"}"}))]
      (is (= {:branch "feat/y" :base "develop"} (:data (merge/fetch-pr-branch "/tmp" 42))))))
  (testing "given an answer with no base branch → an error, not a guess"
    (with-redefs [merge/run-gh-command (constantly (dag/ok {:output "{\"headRefName\":\"feat/y\"}"}))]
      (is (= :branch-not-found (get-in (merge/fetch-pr-branch "/tmp" 42) [:error :code]))))))

(deftest ^{:stratum 0} attempt-merge-rebases-a-stale-branch-onto-its-own-base-test
  (testing "given a PR behind a base that is not main → its branch is rebased onto that base"
    (with-redefs [readiness/evaluate (constantly {:ready? false :blocking [:branch-not-up-to-date]
                                                  :checks {:branch (dag/ok {:up-to-date? false :raw "MERGEABLE BEHIND"})}})
                  merge/read-pr-head (constantly (dag/err :head-unavailable "not read"))
                  merge/fetch-pr-branch (constantly (dag/ok {:branch "feat/y" :base "develop"}))
                  branch-rebase/rebase-pr! (fn [& args] (dag/ok {:rebased? true :new-sha (vec args)}))]
      (is (= {:merged? false :rebased? true :new-sha ["/tmp" "feat/y" "develop"]}
             (:data (merge/attempt-merge "/tmp" 42 merge/default-merge-policy {})))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} attempt-merge-conflicting-engages-resolver-test
  (testing "When branch-check raw classifies as :conflicting AND
            policy enables auto-resolve AND context carries
            :resolve-fn, attempt-merge dispatches to
            conflict-resolution/resolve-pr-conflicts! and returns
            its outcome directly. The lifecycle's outer loop
            re-evaluates merge readiness on the next cycle once
            GitHub re-classifies the PR after the resolution
            commit lands."
    (let [resolver-called? (atom false)
          fake-success (dag/ok {:resolved? true :iterations 1
                                :pushed-sha "fake-sha"
                                :pr-branch "feat/x"})]
      (with-redefs [readiness/evaluate
                    (fn [_ _ _ _] conflicting-readiness)
                    merge/read-pr-head (constantly (dag/err :head-unavailable "not read"))
                    conflict-resolution/resolve-pr-conflicts!
                    (fn [_]
                      (reset! resolver-called? true)
                      fake-success)
                    merge/run-gh-command
                    (fn [_ _]
                      (dag/ok {:output (str "{\"number\":123,"
                                            "\"headRefName\":\"feat/x\","
                                            "\"baseRefName\":\"main\","
                                            "\"headRefOid\":\"abc1234\","
                                            "\"baseRefOid\":\"def5678\"}")}))]
        (let [context {:dag-id (random-uuid) :run-id (random-uuid)
                       :task-id (random-uuid) :pr-id 123
                       :resolve-fn (fn [_] (dag/ok {}))}
              result (merge/attempt-merge "/tmp" 123
                                          merge/default-merge-policy
                                          context)]
          (is (true? @resolver-called?)
              "resolver was invoked for the :conflicting branch state")
          (is (= fake-success result)
              "attempt-merge returns the resolution outcome directly
               — no rebase fallback when conflict-resolution engaged"))))))

(deftest ^{:stratum 1} attempt-merge-conflicting-without-resolver-falls-through-test
  (testing "When the branch is :conflicting but context has no
            :resolve-fn (workflow side didn't inject one), the
            conflict-resolution dispatch declines (returns nil)
            and attempt-merge falls through to the existing
            rebase / not-ready logic. With auto-rebase off, ends
            up as :not-ready."
    (with-redefs [readiness/evaluate
                  (fn [_ _ _ _] conflicting-readiness)
                  merge/read-pr-head (constantly (dag/err :head-unavailable "not read"))]
      (let [policy (assoc merge/default-merge-policy
                          :auto-rebase-on-stale? false)
            context {:dag-id (random-uuid) :run-id (random-uuid)
                     :task-id (random-uuid) :pr-id 123}
            ;; no :resolve-fn on context
            result (merge/attempt-merge "/tmp" 123 policy context)]
        (is (dag/err? result))
        (is (= :not-ready (:code (:error result)))
            "fell through to the not-ready path")))))

(deftest ^{:stratum 1} attempt-merge-conflicting-unresolvable-anomaly-becomes-dag-err-test
  (testing "PR #805 review fix: conflict-resolution can return a
            terminal `:dag-multi-parent-unresolvable` anomaly map.
            Letting that bubble out of attempt-merge breaks the
            implicit dag/ok-or-dag/err contract — callers branching
            on dag/err? would treat the anomaly as a generic blocked
            merge and could retry indefinitely. attempt-merge must
            normalize the anomaly into a dag/err with the distinct
            :code :conflict-unresolvable so the controller / train
            monitor transitions the PR to :failed instead of looping.
            The original anomaly is preserved under :data :anomaly
            for diagnostic surfacing."
    (let [terminal-anomaly {:anomaly/category :anomalies/dag-multi-parent-unresolvable
                            :anomaly/message  "Merge conflict could not be auto-resolved"
                            :resolution/reason :budget-exhausted}]
      (with-redefs [readiness/evaluate
                    (fn [_ _ _ _] conflicting-readiness)
                    conflict-resolution/resolve-pr-conflicts!
                    (fn [_] terminal-anomaly)
                    merge/run-gh-command
                    (fn [_ _]
                      (dag/ok {:output (str "{\"number\":123,"
                                            "\"headRefName\":\"feat/x\","
                                            "\"baseRefName\":\"main\","
                                            "\"headRefOid\":\"abc1234\","
                                            "\"baseRefOid\":\"def5678\"}")}))]
        (let [context {:dag-id (random-uuid) :run-id (random-uuid)
                       :task-id (random-uuid) :pr-id 123
                       :resolve-fn (fn [_] (dag/ok {}))}
              result (merge/attempt-merge "/tmp" 123
                                          merge/default-merge-policy
                                          context)]
          (is (dag/err? result)
              "anomaly normalized into dag/err so callers' dag/err?
               check fires correctly")
          (is (= :conflict-unresolvable (:code (:error result)))
              "distinct code lets controller/monitor transition to
               :failed instead of treating as a generic retry")
          (is (= terminal-anomaly (get-in result [:error :data :anomaly]))
              "original anomaly preserved for diagnostic surfacing"))))))

(deftest ^{:stratum 1} attempt-merge-conflicting-with-policy-disabled-falls-through-test
  (testing "Even with a :resolve-fn on context, if policy's
            :auto-resolve-conflicts? is false, the dispatch
            declines and we fall through to rebase/not-ready.
            Lets operators turn off auto-resolution per-PR
            (e.g. for a PR known to need human attention) without
            removing the wiring globally."
    (let [resolver-called? (atom false)]
      (with-redefs [readiness/evaluate
                    (fn [_ _ _ _] conflicting-readiness)
                    merge/read-pr-head (constantly (dag/err :head-unavailable "not read"))
                    conflict-resolution/resolve-pr-conflicts!
                    (fn [_]
                      (reset! resolver-called? true)
                      (dag/ok {}))]
        (let [policy (assoc merge/default-merge-policy
                            :auto-resolve-conflicts? false
                            :auto-rebase-on-stale? false)
              context {:dag-id (random-uuid) :run-id (random-uuid)
                       :task-id (random-uuid) :pr-id 123
                       :resolve-fn (fn [_] (dag/ok {}))}
              result (merge/attempt-merge "/tmp" 123 policy context)]
          (is (false? @resolver-called?)
              "policy disabled — resolver never called")
          (is (dag/err? result))
          (is (= :not-ready (:code (:error result)))))))))
