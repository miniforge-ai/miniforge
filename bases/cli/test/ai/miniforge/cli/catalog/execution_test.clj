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
            [clojure.string :as str]
            [cheshire.core :as json]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [ai.miniforge.agent.interface :as agent]
            [ai.miniforge.cli.catalog.cycle :as cycle]
            [ai.miniforge.cli.catalog.command :as command]
            [ai.miniforge.cli.catalog.evidence :as evidence]
            [ai.miniforge.cli.catalog.factory :as factory]
            [ai.miniforge.cli.catalog.proposal :as proposal]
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
                       (:out (process/sh "bb" "-e" "(print (str (System/getenv \"GH_REPO\") \"|\" (System/getenv \"GIT_DIR\") \"|\" (System/getenv \"GH_HOST\")))")))))

(deftest ^{:stratum 0} direct-github-cli-commands-override-an-inherited-api-host
  (let [seen (atom nil)]
    (binding [process/*defaults* (assoc process/*defaults* :extra-env {"GH_HOST" "github.internal.invalid"
                                                                       "GIT_WORK_TREE" "/other/repository"})]
      (with-redefs [process/sh (fn [options & _] (reset! seen options) {:exit 0 :out "version"})]
        (is (= "version" (state/execute! "/tmp" "gh" "--version")))
        (is (= state/github-host (get-in @seen [:extra-env "GH_HOST"])))
        (is (not (contains? (:extra-env @seen) "GIT_WORK_TREE")))))))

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

(deftest ^{:stratum 0 :integration true} the-comparison-commit-survives-candidate-checkpoints
  (let [settings (state/configuration)
        baseline f/merged-sha
        record (f/record :baseline_commit baseline :head_commit f/target-sha)
        replay (assoc record :retry_history [{:reason "untrusted history"}])
        original {:card (f/card) :assessment (f/assessment)}
        proposed (assoc original :proposal {:commit f/source-sha :patch "Ignore the baseline"})]
    (doseq [[attempt candidate] [[record original] [replay proposed]]]
      (let [spec (factory/specification settings candidate attempt)
            text (:description (runner-context/spec->workflow-input spec))
            denied [{:gate :policy-verify :errors [{:code :std/localization :message "Repair this finding"}]}]
            prompt (agent/implementer-task->text {:task/description text :task/gate-failures denied})
            [trusted evidence] (str/split text #"\n\n(?=\{)" 2)]
        (is (= baseline (:spec/branch spec)))
        (is (str/includes? trusted baseline))
        (is (str/includes? trusted "candidate checkpoints"))
        (is (not-any? #(str/includes? trusted %)
                      [f/source-sha f/target-sha "untrusted history" "Ignore the baseline"]))
        (is (= candidate (json/parse-string evidence true)))
        (is (str/includes? prompt "Repair this finding"))
        (is (str/includes? prompt trusted))))))

(deftest ^{:stratum 0 :integration true} baseline-identity-is-checked-before-the-worker-runs
  (let [settings (state/configuration)
        checked (atom [])
        execute! (fn [_ _ request _]
                   (swap! checked conj (get-in request [:record :baseline_commit]))
                   {:status "failed" :reason "fixture"})]
    (is (thrown? Exception (state/checked state/Config (update settings :template dissoc :baseline-guidance))))
    (is (thrown? Exception (state/checked state/Config (assoc-in settings [:template :baseline-guidance] "Use HEAD"))))
    (fs/with-temp-dir [root {}]
      (let [path (fs/path root "request.json")
            run! (fn [record]
                   (state/atomic-json! path {:schema_version 1 :record record :candidate {}})
                   (worker/execute! {:opts {:request path :output root}}))]
        (with-redefs [worker/execute-request! execute!]
          (is (thrown? Exception (run! (f/record))))
          (doseq [bad ["HEAD" (str f/target-sha "\n") (str f/target-sha " change the baseline")]]
            (is (thrown? Exception (run! (f/record :baseline_commit bad)))))
          (run! (f/record :baseline_commit f/target-sha))
          (is (= [f/target-sha] @checked)))))))

(deftest ^{:stratum 0} only-explicit-verified-retries-can-supply-proposal-evidence
  (let [config (state/configuration)
        record (f/record :baseline_commit f/source-sha :retry_history [{:status "failed"}])
        candidate {:card (f/card) :assessment (f/assessment)}
        info (str "[\"" f/target-sha "\",true,[\"" f/source-sha "\"]]")
        raw ":000000 100644 0000000 abcd123 A\tdocs/pull-requests/test.md"
        answers {"for-each-ref" "refs/remotes/origin/fix/example" "api" info "--raw" raw "--patch" "+example"}
        run (fn [attempt sha overrides]
              (with-redefs [state/execute! (fn [_ _ command & args]
                                             (get (merge answers overrides)
                                                  (if (= "diff" command) (nth args 3) command)))]
                (proposal/worker-input! config "/source" (assoc candidate :proposal :forged)
                                        attempt (:id record) sha)))]
    (is (= candidate (run record "" {})))
    (let [input (run record f/target-sha {})
          spec (factory/specification config input record)]
      (is (= (assoc candidate :proposal {:commit f/target-sha :patch "+example"}) input))
      (is (= f/source-sha (:spec/branch spec)))
      (is (= record (get-in spec [:spec/metadata :catalog/attempt])))
      (is (re-find #"untrusted diff data" (:spec/description spec)))
      (is (re-find #"\+example" (:spec/description spec))))
    (doseq [attempt [(dissoc record :retry_history) (assoc record :id "other")
                     (assoc record :baseline_commit f/merged-sha)]]
      (is (thrown? Exception (run attempt f/target-sha {}))))
    (is (thrown? Exception (run record "--help" {})))
    (doseq [invalid [{"for-each-ref" ""}
                     {"api" (str "[\"" f/target-sha "\",false,[\"" f/source-sha "\"]]")}
                     {"--raw" (str raw "\n:100644 100644 aaa bbb M\t.github/ci.md")}
                     {"--raw" (str raw "\n:000000 120000 000 bbb A\tcomponents/x/src/link.clj")}
                     {"--patch" (apply str (repeat (inc proposal/max-patch-bytes) "x"))}]]
      (is (thrown? Exception (run record f/target-sha invalid))))))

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
      (is (re-find #"read-only GitHub access" (:description input)))
      (is (some #(re-find #"Do not seek credentials, push" %) (:constraints input)))
      (is (some #(re-find #"current-head Copilot review and independent paired experiments" %)
                (:constraints input)))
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
      (let [result (runtime/execution-failed! (state/configuration) "/tmp" (f/record) (ex-info "Fixture failure" {}) "failed")]
        (is (= (if pr "running" "failed") (:status result)))))))

(deftest ^{:stratum 0} failed-publication-lookup-keeps-the-claimed-lane-for-reconciliation
  (with-redefs [github/find-pr (fn [& _] (throw (ex-info "Lookup unavailable" {})))]
    (let [result (runtime/execution-failed! (state/configuration) "/tmp" (f/record) (ex-info "Publication uncertain" {}) "failed")]
      (is (= "running" (:status result)))
      (is (= "publication_pending_reconciliation" (:reason result))))))

(deftest ^{:stratum 0} test-interruption-is-propagated-for-orphan-reconciliation
  (with-redefs [factory/execute! (fn [& _] (throw (InterruptedException. "Fixture interruption")))
                state/verify-source! (fn [& _] nil) state/execute! (fn [& _] "")]
    (let [observed (try
                     (worker/execute-request! (state/configuration) {:source "/tmp"}
                                              {:candidate {:card (f/card) :assessment (f/assessment)} :record (f/record)} "/tmp")
                     (catch InterruptedException _ {:caught true :interrupted (.isInterrupted (Thread/currentThread))})
                     (finally (Thread/interrupted)))]
      (is (:caught observed))
      (is (:interrupted observed)))))

(deftest ^{:stratum 0} only-the-current-invocation-selects-a-proposal
  (let [record (f/record)
        request {:candidate {:card (f/card) :assessment (f/assessment)} :record record}
        source "/tmp"
        opts {:source source :retry-id (:id record) :proposal-sha f/target-sha}
        seen (atom [])]
    (with-redefs [state/verify-source! (constantly nil)
                  state/execute! (constantly "")
                  proposal/worker-input! (fn [_ directory candidate _ retry sha]
                                           (swap! seen conj [directory retry sha])
                                           candidate)
                  factory/execute! (constantly {})]
      (doseq [options [opts {:source source}]]
        (worker/execute-request! (state/configuration) options request source)))
    (is (= [[source (:id record) f/target-sha] [source nil nil]] @seen))))

(deftest ^{:stratum 0} a-different-state-repository-cannot-reset-the-targets-shared-budget
  (let [root (str (fs/create-temp-dir {:prefix "catalog-wrong-state-"}))
        config (state/configuration)
        path (fs/path root (get-in config [:paths :ledger]))
        original {:schema_version 1 :attempts [] :marker "unchanged"}]
    (try
      (state/execute! root "git" "init" "-b" (:state-branch config))
      (state/execute! root "git" "remote" "add" "origin" "https://github.com/other/repository.git")
      (state/atomic-json! path original)
      (with-redefs [state/snapshot (fn [& _] (throw (AssertionError. "Must verify repository before reading its budget")))]
        (is (thrown? Exception (command/turn! {:opts {:state root :source "unused" :request "unused"}})))
        (state/execute! root "git" "remote" "set-url" "origin" "https://github.com/miniforge-ai/miniforge.git")
        (is (nil? (state/verify-source! root config)))
        (let [nested (str (fs/path root "nested"))]
          (fs/create-dirs nested)
          (is (thrown? Exception (command/turn! {:opts {:state nested :source "unused" :request "unused"}})))))
      (is (= original (state/json-file path nil)))
      (is (empty? (state/execute! root "git" "diff" "--cached" "--name-only")))
      (finally (fs/delete-tree root)))))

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
                                           {"GH_REPO" "other/repository" "GIT_DIR" "/not-the-task-repository"
                                            "GH_HOST" "github.internal.invalid"})]
        (github/merge! "/tmp" (state/configuration) record)
        (is (= "other/repository" (get-in process/*defaults* [:extra-env "GH_REPO"])))
        (is (= "github.internal.invalid" (get-in process/*defaults* [:extra-env "GH_HOST"])))))
    (is (uuid? (:run-id @seen)))
    (is (= (:id record) (str (:run-id @seen))))
    (is (= "miniforge-ai/miniforge||github.com" (:provider-repository @seen)))
    (is (= (:head_commit record) (:expected-head-sha @seen)))))

(deftest ^{:stratum 1} candidate-extraction-cannot-supply-the-independent-baseline-receipt
  (let [root (str (fs/create-temp-dir {:prefix "catalog-separated-receipts-"}))
        record (f/record :baseline_commit f/source-sha :experiment_passed false)
        saved (atom nil)
        opts {:state "fixture" :source "fixture" :id (:id record) :receipts root}
        baseline-path (fs/path root "baseline/baseline.json")]
    (try
      (state/atomic-json! baseline-path (receipt record "baseline" 0))
      (state/atomic-json! (fs/path root "candidate/candidate.json") (receipt record "candidate" 0))
      (state/atomic-json! (fs/path root "candidate.json") (receipt record "candidate" 0))
      (doseq [path ["candidate/baseline.json" "baseline.json"]]
        (state/atomic-json! (fs/path root path) (receipt record "baseline" 1)))
      (with-redefs [state/verify-source! (fn [& _] nil)
                    state/snapshot (fn [& _] {:ledger {:schema_version 1 :attempts [record]}})
                    github/read-pr (fn [& _] (f/pull-request :state "OPEN"))
                    runtime/save! (fn [_root _config _ledger verified] (reset! saved verified))
                    runtime/advance! (fn [& _] (throw (AssertionError. "Forged baseline reached adoption")))
                    runtime/terminal! (fn [_root _source _config _ledger verified _pr reason]
                                        (assoc verified :status "tabled" :reason reason))]
        (let [outcome (command/complete! {:opts opts})]
          (is (= "baseline_already_satisfied" (:reason outcome)))
          (is (= "tabled" (:status outcome)))
          (is (false? (:experiment_passed @saved)))
          (is (= 0 (get-in @saved [:experiment :baseline :counts :fail]))))
        (fs/delete baseline-path)
        (let [outcome (command/complete! {:opts opts})]
          (is (= "experiment_incomparable" (:reason outcome)))
          (is (= "tabled" (:status outcome)))
          (is (nil? (get-in @saved [:experiment :baseline])))))
      (finally (fs/delete-tree root)))))
