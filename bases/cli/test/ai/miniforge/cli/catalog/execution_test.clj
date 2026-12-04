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
(ns ai.miniforge.cli.catalog.execution-test
  (:require [clojure.test :refer [deftest is]]
            [babashka.process :as process]
            [ai.miniforge.cli.catalog.cycle :as cycle]
            [ai.miniforge.cli.catalog.command :as command]
            [ai.miniforge.cli.catalog.evidence :as evidence]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.publication :as publication]
            [ai.miniforge.cli.catalog.worker :as worker]
            [ai.miniforge.cli.catalog.fixtures :as f]
            [ai.miniforge.cli.catalog.github :as github]
            [ai.miniforge.cli.catalog.state :as state]
            [ai.miniforge.cli.catalog.runtime :as runtime]
            [ai.miniforge.cli.workflow-runner :as runner]
            [ai.miniforge.cli.workflow-runner.context :as runner-context]
            [ai.miniforge.pr-lifecycle.interface :as lifecycle]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} receipt [record variant failures]
  {:schema_version 1 :attempt_id (:id record) :variant variant
   :baseline_commit (:baseline_commit record) :head_commit (:head_commit record)
   :observed_commit (if (= variant "baseline") (:baseline_commit record) (:head_commit record))
   :test_digest (apply str (repeat 64 "a")) :exit (if (pos? failures) 1 0)
   :counts {:test 2 :pass (- 3 failures) :fail failures :error 0}})

(defn ^{:stratum 0} checkpoint! [calls _ledger _record _candidate] (swap! calls conj :checkpoint))

(defn ^{:stratum 0} execute! [calls _candidate record]
  (swap! calls conj :paid-execution)
  (assoc record :status "failed" :reason "no_benefit"))

(defn ^{:stratum 0} plan! [_config _candidate _now] (f/record :status "running"))

(defn ^{:stratum 0} now [] "2026-12-04T00:00:00Z")

(defn ^{:stratum 0} capture-merge! [calls _directory _number _policy context]
  (reset! calls (assoc context :provider-repository
                      (:out (process/sh "bb" "-e" "(print (str (System/getenv \"GH_REPO\") \"|\" (System/getenv \"GIT_DIR\")))")))))

(deftest ^{:stratum 0} test-protected-paths-cannot-be-published
  (let [config (state/configuration)]
    (is (publication/allowed-path? config "components/example/src/ai/miniforge/example/core.clj"))
    (is (= :missing-committed-pr-document (publication/publication-refusal config [["M" "components/example/src/example/core.clj"]])))
    (is (= :missing-committed-pr-document (publication/publication-refusal config [["D" "docs/pull-requests/old.md"]])))
    (is (nil? (publication/publication-refusal config [["A" "docs/pull-requests/change.md"]])))
    (doseq [path [".github/workflows/ci.yml" "deps.edn" "standards/miniforge/agents.md"
                  "components/example/deps.edn" "bases/cli/src/ai/miniforge/cli/catalog/state.clj"
                  "components/example/.credentials.edn" "components/llm/resources/llm/client-defaults.edn"
                  "components/workflow-software-factory/resources/workflows/canonical-sdlc-v2.0.0.edn"
                  "components/agent/resources/config/agent/tool-policy.edn"]]
      (is (not (publication/allowed-path? config path))))))

(deftest ^{:stratum 0} test-merge-needs-all-independent-receipts-on-the-owned-head
  (let [config (state/configuration)
        checks (mapv #(hash-map :name % :conclusion "SUCCESS") (:required-checks config))
        record (f/record :factory_review_passed true :experiment_passed true)
        review {:author {:login "copilot-pull-request-reviewer"} :commit {:oid f/target-sha} :state "COMMENTED"
                :body (:copilot-approval-marker config)}
        pr (f/pull-request :state "OPEN" :statusCheckRollup checks :reviews [review])
        threads {:nodes [] :pageInfo {:hasNextPage false}}]
    (is (github/merge-ready? config record pr threads))
    (is (not (github/merge-ready? config record pr nil)))
    (is (not (github/merge-ready? config record pr {:nodes [] :pageInfo {:hasNextPage true}})))
    (is (not (github/merge-ready? config (dissoc record :experiment_passed) pr threads)))
    (is (not (github/merge-ready? config record (assoc pr :reviews []) threads)))
    (let [finding (assoc review :body "### 🔵 Needs a closer look\n\n**No open issues**\nA previously missed issue remains.")]
      (is (not (github/merge-ready? config record (assoc pr :reviews [finding]) threads)))
      (is (not (github/merge-ready? config record (assoc pr :reviews [review finding]) threads))))
    (is (not (github/merge-ready? config record (assoc pr :headRefOid f/source-sha) threads)))))

(deftest ^{:stratum 0} test-workflow-source-is-pinned-to-the-claimed-baseline
  (let [record (f/record :baseline_commit f/source-sha)
        spec (factory/specification (state/configuration) {:card (f/card) :assessment (f/assessment)} record)]
    (is (= f/source-sha (:spec/branch spec)))))

(deftest ^{:stratum 0} test-review-retries-are-bounded-and-orphans-expire
  (let [config (state/configuration)
        record (f/record :review_requests 0)
        pr (f/pull-request :state "OPEN" :reviews [])]
    (is (runtime/review-due? config record pr))
    (is (not (runtime/review-due? config (assoc record :review_requests (:max-review-requests config)) pr)))
    (is (runtime/expired? config (assoc record :started_at "2020-01-01T00:00:00Z")))))

(deftest ^{:stratum 0} test-factory-invocation-retains-provenance-and-disables-all-early-publication
  (let [seen (atom nil)
        record (f/record :baseline_commit f/source-sha)]
    (with-redefs [runner/run-workflow-from-spec! (fn [spec opts] (reset! seen [spec opts]))]
      (factory/execute! (state/configuration) {:card (f/card) :assessment (f/assessment)} record "/tmp/source" "/tmp/spec.edn"))
    (let [[spec opts] @seen
          input (runner-context/spec->workflow-input spec)]
      (is (= record (get-in input [:metadata :catalog/attempt])))
      (is (= f/source-sha (:spec/branch spec)))
      (is (= f/source-sha (get-in opts [:execution-opts :expected-start-commit])))
      (is (false? (get-in opts [:execution-opts :create-pr?])))
      (is (true? (get-in opts [:execution-opts :disable-dag-execution]))))))

(deftest ^{:stratum 0} test-publication-rejects-another-branch-before-any-git-effect
  (let [record (f/record)
        prepared {:branch "main" :base-branch "main"}]
    (with-redefs [publication/restore-publication-worktree! (fn [& _] (throw (AssertionError. "Must not mutate Git")))]
      (is (= :publication-ownership-mismatch
             (get-in (publication/with-checkout! (state/configuration) record prepared "/tmp" identity) [:errors 0 :type]))))))

(deftest ^{:stratum 0} test-definite-failure-is-recorded-but-uncertain-publication-stays-active
  (doseq [pr [nil (f/pull-request)]]
    (with-redefs [github/find-pr (constantly pr)]
      (let [result (runtime/execution-failed! (state/configuration) "/tmp" (f/record) (ex-info "Fixture failure" {}))]
        (is (= (if pr "running" "failed") (:status result)))))))

(deftest ^{:stratum 0} test-interruption-is-propagated-for-orphan-reconciliation
  (with-redefs [factory/execute! (fn [& _] (throw (InterruptedException. "Fixture interruption")))
                state/verify-source! (fn [& _] nil) state/execute! (fn [& _] "")]
    (let [observed (try
                     (worker/execute-request! (state/configuration) "/tmp"
                                              {:candidate {:card (f/card) :assessment (f/assessment)} :record (f/record)} "/tmp")
                     (catch InterruptedException _ {:caught true :interrupted (.isInterrupted (Thread/currentThread))})
                     (finally (Thread/interrupted)))]
      (is (:caught observed))
      (is (:interrupted observed)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-mismatched-source-repository-is-rejected-before-fetch-or-paid-work
  (let [calls (atom [])]
    (with-redefs [state/execute! (fn [_ & args] (swap! calls conj args)
                                  (if (= "git" (first args)) "https://github.com/other/repo.git" "other/repo"))]
      (is (thrown? Exception (command/plan! "/tmp/source" "" (state/configuration) {} (now)))))
    (is (not-any? #(some #{"fetch"} %) @calls))))

(deftest ^{:stratum 1} test-unresolved-publication-retains-the-reconciliation-lane
  (doseq [type [:pr-unresolved :pr-unconfirmed :pr-create-failed]]
    (is (= "running" (:status (factory/outcome (f/record) {} {:errors [{:type type}]} (now)))))))

(deftest ^{:stratum 1} test-claim-is-durable-before-paid-work-and-failure-is-retained
  (let [calls (atom [])
        effects {:now now :plan plan! :checkpoint (partial checkpoint! calls) :execute (partial execute! calls)}
        result (cycle/start! effects {} {:ledger (state/empty-ledger)} {:card (f/card)})]
    (is (= [:checkpoint :paid-execution :checkpoint] @calls))
    (is (= "failed" (:status result)))))

(deftest ^{:stratum 1} test-one-daily-start-does-not-block-cheap-reconciliation
  (let [config {:max-new-attempts-per-day 1}
        started (f/record :started_at (now))]
    (is (cycle/daily-budget-available? config (state/empty-ledger) (now)))
    (is (not (cycle/daily-budget-available? config {:attempts [started]} (now))))))

(deftest ^{:stratum 1} test-independent-experiment-rejects-invalid-comparisons
  (let [record (f/record :baseline_commit f/source-sha)
        baseline (receipt record "baseline" 1)
        candidate (receipt record "candidate" 0)]
    (is (evidence/improved? record baseline candidate))
    (is (= "experiment_incomparable" (evidence/failure-reason record nil candidate)))
    (is (= "baseline_already_satisfied" (evidence/failure-reason record (receipt record "baseline" 0) candidate)))
    (doseq [[before after] [[(assoc-in baseline [:counts :error] 1) candidate]
                           [(assoc-in baseline [:counts :fail] 0) candidate]
                           [baseline (assoc candidate :head_commit f/merged-sha)]
                           [baseline (assoc candidate :test_digest (apply str (repeat 64 "b")))]
                           [(assoc-in baseline [:counts :error] nil) candidate]
                           [baseline (assoc candidate :exit nil)]
                           [baseline (assoc candidate :exit "0")]
                           [baseline (assoc-in candidate [:counts :pass] 0)]
                           [baseline (assoc-in candidate [:counts :pass] nil)]
                           [baseline (assoc-in candidate [:counts :pass] 2)]
                           [baseline (assoc-in candidate [:counts :test] 0)]]]
      (is (not (evidence/improved? record before after))))))

(deftest ^{:stratum 1} test-already-satisfied-is-a-table-outcome-without-an-adoption-claim
  (let [context {:execution/status :completed
                 :execution/phase-results {:release {:result {:status :success :output {:skipped true}}}}}
        outcome (factory/outcome (f/record) context nil (now))]
    (is (= "tabled" (:status outcome)))
    (is (= "factory_reported_already_satisfied" (:reason outcome)))))

(deftest ^{:stratum 1} test-merge-adapts-persisted-identity-to-the-governed-grant-contract
  (let [seen (atom nil)
        record (f/record)]
    (with-redefs [lifecycle/attempt-merge (partial capture-merge! seen)
                  state/verify-source! (fn [& _] nil)]
      (binding [process/*defaults* (update process/*defaults* :extra-env merge
                                          {"GH_REPO" "other/repository" "GIT_DIR" "/not-the-task-repository"})]
        (github/merge! "/tmp" (state/configuration) record)
        (is (= "other/repository" (get-in process/*defaults* [:extra-env "GH_REPO"])))))
    (is (uuid? (:run-id @seen)))
    (is (= (:id record) (str (:run-id @seen))))
    (is (= "miniforge-ai/miniforge|" (:provider-repository @seen)))
    (is (= (:head_commit record) (:expected-head-sha @seen)))))
