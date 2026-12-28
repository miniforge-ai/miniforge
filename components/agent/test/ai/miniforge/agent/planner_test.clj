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
(ns ai.miniforge.agent.planner-test
  "Tests for the Planner agent."
  (:require
   [clojure.test :as test :refer [deftest testing is]]
   [clojure.string :as str]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.planner :as planner]
   [ai.miniforge.agent.planner.budget :as planner-budget]
   [ai.miniforge.agent.planner.plan :as planner-plan]
   [ai.miniforge.agent.planner.prompt :as planner-prompt]
   [ai.miniforge.agent.planner.session :as planner-session]
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Regression-floor constants
(def ^{:stratum 0} ^:private min-total-budget-ms
  "Floor for the planner main-turn :max-total-ms. Below this, planners
   still writing their plan are cut mid-turn: completed dogfood planner
   turns have taken up to 588s, and two turns cut at a 600s ceiling were
   still writing."
  1200000)

;; Test fixtures
(def ^{:stratum 0} valid-plan
  {:plan/id (random-uuid)
   :plan/name "test-plan"
   :plan/tasks [{:task/id (random-uuid)
                 :task/description "Implement feature"
                 :task/type :implement
                 :task/acceptance-criteria ["Feature works"]
                 :task/estimated-effort :medium}]
   :plan/estimated-complexity :medium
   :plan/risks ["None identified"]})

(def ^{:stratum 0} minimal-plan
  {:plan/id (random-uuid)
   :plan/name "minimal"
   :plan/tasks []})

;; Agent creation tests
(deftest ^{:stratum 0} create-planner-test
  (testing "creates planner with default config"
    (let [agent (planner/create-planner)]
      (is (some? agent))
      (is (= :planner (:role agent)))
      (is (string? (:system-prompt agent)))
      (is (= {:tokens 100000 :cost-usd 5.0}
             (get-in agent [:config :budget])))))

  (testing "creates planner with custom config"
    (let [agent (planner/create-planner {:config {:temperature 0.5}})]
      (is (= 0.5 (get-in agent [:config :temperature])))))

  (testing "creates planner with logger"
    (let [[logger _] (log/collecting-logger)
          agent (planner/create-planner {:logger logger})]
      (is (some? (:logger agent))))))

;; Invoke tests
(deftest ^{:stratum 0} planner-invoke-test
  (testing "returns error data when no LLM backend provided"
    (let [agent (planner/create-planner)
          result (core/invoke agent {} "Build a user login system")]
      (is (= :error (:status result)))
      (is (= "No LLM backend provided for planner agent"
             (get-in result [:error :message])))
      (is (= :anomalies.agent/llm-error
             (get-in result [:error :data :anomaly/category])))))

  (testing "returns error data with context but no LLM backend"
    (let [agent (planner/create-planner)
          result (core/invoke agent {:codebase {:has-tests? true}}
                              "Add feature to existing codebase")]
      (is (= :error (:status result)))
      (is (= "No LLM backend provided for planner agent"
             (get-in result [:error :message])))))

  (testing "writes existing files into the planner context cache"
    (let [cached-files (atom nil)
          fake-llm-client {:type :fake}
          fake-plan {:plan/id (random-uuid)
                     :plan/name "cache-test"
                     :plan/tasks []}
          input {:description "Plan this"
                 :task/existing-files [{:path "src/foo.clj"
                                        :content "(ns foo)"
                                        :truncated? false}]}
          agent (planner/create-planner {:llm-backend fake-llm-client})]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    artifact-session/write-context-cache-for-session!
                    (fn [session files]
                      (reset! cached-files files)
                      session)
                    artifact-session/with-session
                    (fn [_context body-fn]
                      {:llm-result (body-fn {:dir "/tmp/fake-session"
                                             :workdir "/tmp/fake-workdir"
                                             :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                             :mcp-allowed-tools []
                                             :supervision {}
                                             :pre-session-snapshot {}})
                       :artifact nil
                       :worktree-artifacts {}
                       :context-misses nil
                       :pre-session-snapshot {}
                       :session-mode :host})
                    llm/success? (constantly true)
                    llm/get-content (constantly (str "```clojure\n" (pr-str fake-plan) "\n```"))
                    llm/chat (fn [_client _prompt _opts] {:status :success})
                    llm/chat-stream (fn [_client _prompt _on-chunk _opts] {:status :success})]
        (core/invoke agent {:llm-backend fake-llm-client} input)
        (is (= {"src/foo.clj" "(ns foo)"} @cached-files)))))

  (testing "accepts a submitted artifact even when the LLM response is classified as failure"
    (let [fake-llm-client {:type :fake}
          submitted-plan {:plan/id (random-uuid)
                          :plan/name "artifact-wins"
                          :plan/tasks []}
          agent (planner/create-planner {:llm-backend fake-llm-client})]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context _body-fn]
                      {:llm-result {:status :error}
                       :artifact submitted-plan
                       :worktree-artifacts {}
                       :context-misses nil
                       :pre-session-snapshot {}
                       :session-mode :host})
                    llm/success? (constantly false)
                    llm/get-content (constantly "")
                    llm/get-error (constantly {:message "Adaptive timeout"})]
        (let [result (core/invoke agent {:llm-backend fake-llm-client}
                                  {:description "Plan this"})]
          (is (= :success (:status result)))
          (is (= "artifact-wins" (get-in result [:output :plan/name]))))))

    (testing "accepts parseable EDN from error stdout"
      (let [fake-llm-client {:type :fake}
            stdout-plan {:plan/id (random-uuid)
                         :plan/name "stdout-plan"
                         :plan/tasks []}
            agent (planner/create-planner {:llm-backend fake-llm-client})]
        (with-redefs [model/resolve-llm-client-for-role
                      (fn [_role provided] provided)
                      artifact-session/with-session
                      (fn [_context body-fn]
                        {:llm-result (body-fn {:dir "/tmp/fake-session"
                                               :workdir "/tmp/fake-workdir"
                                               :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                               :mcp-allowed-tools []
                                               :supervision {}
                                               :pre-session-snapshot {}})
                         :artifact nil
                         :worktree-artifacts {}
                         :context-misses nil
                         :pre-session-snapshot {}
                         :session-mode :host})
                      llm/chat (fn [_client _prompt _opts]
                                 {:status :error
                                  :type "adaptive_timeout"
                                  :message "Adaptive timeout"
                                  :stdout (str "```clojure\n" (pr-str stdout-plan) "\n```")})
                      llm/success? #(= :success (:status %))
                      llm/get-content :content
                      llm/get-error identity]
          (let [result (core/invoke agent {:llm-backend fake-llm-client}
                                    {:description "Plan this"})]
            (is (= :success (:status result)))
            (is (= "stdout-plan" (get-in result [:output :plan/name])))))))

    (testing "retries once with submission-only prompt when analysis exists but no plan was submitted"
      (let [fake-llm-client {:type :fake}
            prompts (atom [])
            call-count (atom 0)
            submitted-plan {:plan/id (random-uuid)
                            :plan/name "retry-plan"
                            :plan/tasks []}
            first-response {:status :error
                            :type "adaptive_timeout"
                            :message "Adaptive timeout"
                            :stdout "Sufficient data. Architectural picture is clear.\n\nWriting the plan now."}
            second-response {:status :success
                             :content ""}
            responses (atom [first-response second-response])
            agent (planner/create-planner {:llm-backend fake-llm-client})]
        (with-redefs [model/resolve-llm-client-for-role
                      (fn [_role provided] provided)
                      artifact-session/with-session
                      (fn [_context body-fn]
                        (let [n (swap! call-count inc)
                              llm-result (body-fn {:dir "/tmp/fake-session"
                                                   :workdir "/tmp/fake-workdir"
                                                   :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                                   :mcp-allowed-tools []
                                                   :supervision {}
                                                   :pre-session-snapshot {}})]
                          {:llm-result llm-result
                           :artifact (when (= n 2) submitted-plan)
                           :worktree-artifacts {}
                           :context-misses nil
                           :pre-session-snapshot {}
                           :session-mode :host}))
                      llm/chat (fn [_client prompt _opts]
                                 (swap! prompts conj prompt)
                                 (let [response (first @responses)]
                                   (swap! responses rest)
                                   response))
                      llm/success? #(= :success (:status %))
                      llm/get-content :content
                      llm/get-error identity]
          (let [result (core/invoke agent {:llm-backend fake-llm-client}
                                    {:description "Plan this"})]
            (is (= :success (:status result)))
            (is (= "retry-plan" (get-in result [:output :plan/name])))
            (is (= 2 @call-count))
            (is (= 2 (count @prompts)))
            (is (not (str/includes? (first @prompts) "artifact submission MCP tool")))
            (is (str/includes? (first @prompts) ".miniforge/plan.edn"))
            (is (str/includes? (second @prompts) "Do NOT explore further"))
            (is (str/includes? (second @prompts) "Write `.miniforge/plan.edn`"))))))))

(deftest ^{:stratum 0} planner-retry-answer-channel-merges-test
  ;; §7.7.2: the submission retry runs its own session with its own
  ;; answers.edn. Its recorded answers APPEND after the primary log
  ;; (last-recording-wins includes an answer revised during the retry)
  ;; and a torn log in either session wins the merged marker — without
  ;; this, answers recorded during a successful retry persist as absent.
  (let [run-retry
        (fn [primary-channel retry-channel]
          (let [fake-llm-client {:type :fake}
                call-count (atom 0)
                submitted-plan {:plan/id (random-uuid)
                                :plan/name "retry-plan"
                                :plan/tasks []}
                first-response {:status :error
                                :type "adaptive_timeout"
                                :message "Adaptive timeout"
                                :stdout "Sufficient data. Writing the plan now."}
                second-response {:status :success :content ""}
                responses (atom [first-response second-response])
                agent (planner/create-planner {:llm-backend fake-llm-client})]
            (with-redefs [model/resolve-llm-client-for-role
                          (fn [_role provided] provided)
                          artifact-session/with-session
                          (fn [_context body-fn]
                            (let [n (swap! call-count inc)
                                  llm-result (body-fn {:dir "/tmp/fake-session"
                                                       :workdir "/tmp/fake-workdir"
                                                       :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                                       :mcp-allowed-tools []
                                                       :supervision {}
                                                       :pre-session-snapshot {}})
                                  channel (if (= n 1) primary-channel retry-channel)]
                              (merge {:llm-result llm-result
                                      :artifact (when (= n 2) submitted-plan)
                                      :worktree-artifacts {}
                                      :context-misses nil
                                      :pre-session-snapshot {}
                                      :session-mode :host}
                                     channel)))
                          llm/chat (fn [_client _prompt _opts]
                                     (let [response (first @responses)]
                                       (swap! responses rest)
                                       response))
                          llm/success? #(= :success (:status %))
                          llm/get-content :content
                          llm/get-error identity]
              (let [result (core/invoke agent {:llm-backend fake-llm-client}
                                        {:description "Plan this"})]
                (is (= :success (:status result)))
                (is (= 2 @call-count) "the submission retry ran")
                result))))]
    (testing "retry answers append AFTER the primary log"
      (let [result (run-retry {:codex-answers [{:peg-id "peg-a" :answer "no" :timestamp "t1"}]
                               :codex-answer-log :recorded}
                              {:codex-answers [{:peg-id "peg-a" :answer "yes" :timestamp "t2"}]
                               :codex-answer-log :recorded})]
        (is (= [{:peg-id "peg-a" :answer "no" :timestamp "t1"}
                {:peg-id "peg-a" :answer "yes" :timestamp "t2"}]
               (:codex-answers result))
            "primary first, retry appended — last-recording-wins sees t2")
        (is (= :recorded (:codex-answer-log result)))))
    (testing "a torn retry log wins the merged marker"
      (let [result (run-retry {:codex-answers [{:peg-id "peg-a" :answer "no" :timestamp "t1"}]
                               :codex-answer-log :recorded}
                              {:codex-answers nil
                               :codex-answer-log :unreadable})]
        (is (= [{:peg-id "peg-a" :answer "no" :timestamp "t1"}]
               (:codex-answers result))
            "the primary session's answers survive a torn retry log")
        (is (= :unreadable (:codex-answer-log result))
            "LOST retry observations must not read as a clean record")))
    (testing "§7.4.2: retry context_reads append after the primary's"
      (let [read-a {:path ".miniforge/codex-pin.md" :source :cache :timestamp "t1"}
            read-b {:path "src/x.clj" :source :filesystem :timestamp "t2"}
            result (run-retry {:context-reads [read-a]} {:context-reads [read-b]})]
        (is (= [read-a read-b] (:context-reads result))
            "a pin read in either session counts as read")))
    (testing "neither session surfaced a reads log: no :context-reads key"
      (let [result (run-retry {} {})]
        (is (not (contains? result :context-reads))
            "absent stays absent, so :pin-read? reads nil (unknown)")))))

(deftest ^{:stratum 0} planner-system-prompt-includes-behavior-addendum-test
  ;; Pins the wiring that lets the planner agent see the phase-filtered
  ;; standards rules `phase/load-and-filter-behaviors :plan` produces.
  ;; Without this, rules targeting :plan (specification-standards,
  ;; simple-made-easy, …) stay invisible to the planner the same way
  ;; the reviewer was blind to them before #945.
  (testing ":task/behavior-addendum on the input is appended to the LLM :system opt"
    (let [captured (atom nil)
          fake-llm-client {:type :fake}
          fake-plan {:plan/id (random-uuid)
                     :plan/name "addendum-test"
                     :plan/tasks []}
          addendum "\n\n## Policy Rules — Required Behaviors\n\n1. Plan rule body."
          agent (planner/create-planner {:llm-backend fake-llm-client})]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context body-fn]
                      (let [llm-result (body-fn {:dir "/tmp/fake-session"
                                                 :workdir "/tmp/fake-workdir"
                                                 :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                                 :mcp-allowed-tools []
                                                 :supervision {}
                                                 :pre-session-snapshot {}})]
                        {:llm-result llm-result
                         :artifact fake-plan
                         :worktree-artifacts {}
                         :context-misses nil
                         :pre-session-snapshot {}
                         :session-mode :host}))
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:status :success :content ""})
                    llm/success? #(= :success (:status %))
                    llm/get-content :content]
        (core/invoke agent {:llm-backend fake-llm-client}
                     {:description "Plan this"
                      :task/behavior-addendum addendum})
        (is (some? @captured) "LLM client should have been called")
        (let [system-prompt (:system @captured)]
          (is (string? system-prompt))
          (is (str/includes? system-prompt "Policy Rules")
              "appended addendum must surface in the LLM :system opt — the whole point of the wiring")
          (is (str/includes? system-prompt "Plan rule body.")
              "rule body text must reach the LLM verbatim"))))))

(deftest ^{:stratum 0} planner-system-prompt-empty-when-no-addendum-test
  (testing "absent :task/behavior-addendum is treated as empty — no nil concat"
    (let [captured (atom nil)
          fake-llm-client {:type :fake}
          fake-plan {:plan/id (random-uuid)
                     :plan/name "no-addendum"
                     :plan/tasks []}
          agent (planner/create-planner {:llm-backend fake-llm-client})]
      (with-redefs [model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context body-fn]
                      (let [llm-result (body-fn {:dir "/tmp/fake-session"
                                                 :workdir "/tmp/fake-workdir"
                                                 :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                                 :mcp-allowed-tools []
                                                 :supervision {}
                                                 :pre-session-snapshot {}})]
                        {:llm-result llm-result
                         :artifact fake-plan
                         :worktree-artifacts {}
                         :context-misses nil
                         :pre-session-snapshot {}
                         :session-mode :host}))
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:status :success :content ""})
                    llm/success? #(= :success (:status %))
                    llm/get-content :content]
        (core/invoke agent {:llm-backend fake-llm-client}
                     {:description "Plan this"})
        (is (some? @captured))
        (let [system-prompt (:system @captured)]
          (is (string? system-prompt)
              ":system must always be a string (default \"\" when no addendum)")
          (is (pos? (count system-prompt))))))))

;------------------------------------------------------------------------------ Layer 3.5
;; Already-satisfied validation tests
(deftest ^{:stratum 0} validate-already-satisfied-test
  (testing "rejects when no evidence provided"
    (let [result (planner-plan/validate-already-satisfied
                  {:plan/status :already-satisfied :plan/evidence []}
                  ["A function named `export-capsule-artifacts!` exists"])]
      (is (not (:valid? result)))
      (is (str/includes? (:reason result) "No evidence"))))

  (testing "rejects when acceptance criteria names function not in evidence"
    (let [result (planner-plan/validate-already-satisfied
                  {:plan/status :already-satisfied
                   :plan/evidence [{:requirement "Export artifacts"
                                    :satisfied-by "runner.clj"
                                    :proof "release-execution-environment! in finally block"}]}
                  ["A function named `export-capsule-artifacts!` exists in runner.clj"])]
      (is (not (:valid? result)))
      (is (str/includes? (:reason result) "not found in evidence"))))

  (testing "accepts when evidence mentions the required function"
    (let [result (planner-plan/validate-already-satisfied
                  {:plan/status :already-satisfied
                   :plan/evidence [{:requirement "Export artifacts"
                                    :satisfied-by "runner.clj"
                                    :proof "export-capsule-artifacts! function at line 320"}]}
                  ["A function named `export-capsule-artifacts!` exists in runner.clj"])]
      (is (:valid? result))))

  (testing "accepts when no acceptance criteria reference function names"
    (let [result (planner-plan/validate-already-satisfied
                  {:plan/status :already-satisfied
                   :plan/evidence [{:requirement "Feature works"
                                    :satisfied-by "core.clj"
                                    :proof "Implementation complete"}]}
                  ["Feature is implemented" "Tests pass"])]
      (is (:valid? result))))

  (testing "given a criterion written as a map → a function it names is required too"
    (is (not (:valid? (planner-plan/validate-already-satisfied
                       {:plan/status :already-satisfied
                        :plan/evidence [{:requirement "Done" :satisfied-by "x.clj" :proof "yes"}]}
                       [{:criterion "`missing-fn` exists"}])))))

  (testing "given a criterion that names a function → only that whole name in
            the evidence counts, with or without a namespace"
    (doseq [[criterion proof valid?]
            [["`wanted-fn` exists"      "unwanted-fn"               false]
             ["`wanted-fn` exists"      "wanted-fn-test"            false]
             ["`wanted-fn` exists"      "wanted-fn!"                false]
             ["`wanted-fn` exists"      "wanted-fn.clj"             false]
             ["`wanted-fn` exists"      "wanted-fn/other-fn"        false]
             ["`wanted-fn` exists"      "src/wanted-fn/core.clj"    false]
             ["`wanted-fn` exists"      "all of src/wanted-fn/"     false]
             ["`wanted-fn` exists"      "(defn wanted-fn [x])"      true]
             ["`wanted-fn` exists"      "a.b/other-fn my.ns/wanted-fn" true]
             ["`wanted-fn` exists"      "Calls `sut/wanted-fn`."    true]
             ["`wanted-fn` exists"      "wanted-fn's finally block" true]
             ["`my.ns/register!` runs"  "yes"                       false]
             ["`my.ns/register!` runs"  "register! in my/ns.clj"    true]
             ["`ready?` is public"      "ready"                     false]
             ["`ready?` is public"      "ns/ready? at line 3"       true]
             ["`spec->text` is public"  "spec and text"             false]
             ["It writes `plan.edn`"    "write-plan!"               true]]]
      (is (= valid? (:valid? (planner-plan/validate-already-satisfied
                              {:plan/status :already-satisfied
                               :plan/evidence [{:satisfied-by "a.clj:12" :proof proof}]}
                              [criterion])))
          (str criterion " / " proof))))

  (testing "accepts with nil acceptance criteria"
    (let [result (planner-plan/validate-already-satisfied
                  {:plan/status :already-satisfied
                   :plan/evidence [{:requirement "Done" :satisfied-by "x.clj" :proof "yes"}]}
                  nil)]
      (is (:valid? result)))))

(deftest ^{:stratum 0} the-planner-is-shown-and-held-to-the-acceptance-criteria-test
  (testing "given a task with criteria → the prompt has them, and a claim that
            the work is done is refused when its evidence does not name the
            function a criterion names; a criterion written as a map is
            shown as the string a plan's criteria must be"
    (let [prompt (atom nil)
          claim {:plan/status :already-satisfied
                 :plan/evidence [{:requirement "r" :satisfied-by "a.clj" :proof "other-fn"}]}]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                    planner-session/invoke-planner-session
                    (fn [_session _client user-prompt & _]
                      (reset! prompt user-prompt)
                      {:success true :content (pr-str claim)})
                    artifact-session/with-session
                    (fn [_context body-fn]
                      {:llm-result (body-fn {}) :artifact claim :worktree-artifacts {}})]
        (let [result (core/invoke (planner/create-planner {})
                                  {:llm-backend {:type :fake}}
                                  {:task/type :plan
                                   :task/description "d"
                                   :task/acceptance-criteria ["`wanted-fn` exists"
                                                              {:criterion "It runs"}]})]
          (is (str/includes? @prompt (pr-str ["`wanted-fn` exists"
                                              (pr-str {:criterion "It runs"})])))
          (is (str/includes? (str (:error result)) "claim rejected")))))))

(deftest ^{:stratum 0} task-dependency-order-test
  (testing "returns tasks in dependency order"
    (let [task-a-id (random-uuid)
          task-b-id (random-uuid)
          task-c-id (random-uuid)
          plan {:plan/tasks [{:task/id task-b-id
                              :task/description "B depends on A"
                              :task/type :test
                              :task/dependencies [task-a-id]}
                             {:task/id task-a-id
                              :task/description "A is first"
                              :task/type :implement}
                             {:task/id task-c-id
                              :task/description "C depends on B"
                              :task/type :review
                              :task/dependencies [task-b-id]}]}
          ordered (planner-plan/task-dependency-order plan)]
      (is (= 3 (count ordered)))
      ;; A should come before B, B before C
      (is (< (.indexOf (map :task/id ordered) task-a-id)
             (.indexOf (map :task/id ordered) task-b-id)))
      (is (< (.indexOf (map :task/id ordered) task-b-id)
             (.indexOf (map :task/id ordered) task-c-id)))))

  (testing "handles tasks with no dependencies"
    (let [plan {:plan/tasks [{:task/id (random-uuid)
                              :task/description "Independent A"
                              :task/type :implement}
                             {:task/id (random-uuid)
                              :task/description "Independent B"
                              :task/type :test}]}
          ordered (planner-plan/task-dependency-order plan)]
      (is (= 2 (count ordered))))))

;; Full cycle tests
(deftest ^{:stratum 0} planner-cycle-test
  (testing "full invoke-validate cycle returns error data without LLM"
    (let [agent (planner/create-planner)
          result (core/cycle-agent agent {} "Create a REST API endpoint")]
      (is (= :error (:status result)))
      (is (= "No LLM backend provided for planner agent"
             (get-in result [:error :message]))))))

;; Tool-disallow-list — role-scoped restriction so the planner cannot
;; bypass the context MCP by using native filesystem tools.
(deftest ^{:stratum 0} planner-disallowed-tools-contents-test
  (testing "planner-disallowed-tools names the native file/shell tools"
    (let [dt @#'planner-session/planner-disallowed-tools]
      (is (vector? dt))
      (is (every? string? dt))
      (doseq [t ["Read" "Bash" "Grep" "Glob" "Agent" "LS"]]
        (is (some #{t} dt)
            (str "expected " t " in disallowed-tools")))))

  (testing "planner-disallowed-tools does NOT include Write"
    ;; Write is the container-promotion submission path — .miniforge/plan.edn.
    (is (nil? (some #{"Write"} @#'planner-session/planner-disallowed-tools))))

  (testing "planner-disallowed-tools does NOT include the MCP context tools"
    ;; Those are the replacement for the native tools. Disallowing them
    ;; would leave the planner with no way to read files at all.
    (doseq [t ["mcp__context__context_read"
               "mcp__context__context_grep"
               "mcp__context__context_glob"]]
      (is (nil? (some #{t} @#'planner-session/planner-disallowed-tools))
          (str "MCP context tool " t " must NOT be disallowed"))))

  (testing "planner-disallowed-tools does NOT (yet) include WebSearch/WebFetch"
    ;; Disabling these without a cached-MCP replacement regresses
    ;; capability — see work/planner-convergence-and-artifact-submission
    ;; GROUP 2B. They ship with the web-cache MCP base, not here.
    (doseq [t ["WebSearch" "WebFetch"]]
      (is (nil? (some #{t} @#'planner-session/planner-disallowed-tools))
          (str t " should not be disallowed until GROUP 2B ships")))))

(deftest ^{:stratum 0} planner-passes-disallowed-tools-to-llm-test
  (testing ":disallowed-tools reaches the LLM client via mcp-opts"
    (let [captured (atom nil)
          fake-llm-client {:type :fake}
          fake-plan {:plan/id (random-uuid)
                     :plan/name "stub"
                     :plan/tasks [{:task/id (random-uuid)
                                   :task/description "t"
                                   :task/type :implement
                                   :task/acceptance-criteria ["ok"]
                                   :task/estimated-effort :small}]}]
      (with-redefs [llm/success? (constantly true)
                    llm/get-content (constantly (str "```clojure\n"
                                                     (pr-str fake-plan)
                                                     "\n```"))
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:status :success})
                    llm/chat-stream (fn [_client _prompt _on-chunk opts]
                                      (reset! captured opts)
                                      {:status :success})
                    model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context body-fn]
                      ;; Minimal session stub — just enough for body-fn to
                      ;; produce mcp-opts and call the (redefd) llm fns.
                      (let [result (body-fn {:dir "/tmp/fake-session"
                                             :workdir "/tmp/fake-workdir"
                                             :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                             :mcp-allowed-tools []
                                             :supervision {}
                                             :pre-session-snapshot {}})]
                        {:llm-result result
                         :artifact nil
                         :worktree-artifacts {}
                         :context-misses nil
                         :pre-session-snapshot {}
                         :session-mode :host}))]
        (let [agent (planner/create-planner {:llm-backend fake-llm-client})]
          (try
            (core/invoke agent {:llm-backend fake-llm-client
                                :title "t"
                                :description "t"
                                :intent "t"}
                         "build a thing")
            (catch Exception _))
          (is (some? @captured) "LLM client should have been called")
          (is (vector? (:disallowed-tools @captured)))
          (is (= @#'planner-session/planner-disallowed-tools
                 (:disallowed-tools @captured))
              ":disallowed-tools opt must equal the planner's role-scoped list"))))))

(deftest ^{:stratum 0} planner-request-leaves-the-model-to-the-client-test
  (testing "a codex run's planner request carries no model of its own"
    ;; The client is the one resolve-llm-client-for-role returns for codex:
    ;; no model, so the codex CLI uses its own. A model the planner put in
    ;; the request would override that.
    (let [captured (atom nil)
          codex-client (llm/create-client {:backend :codex})]
      (with-redefs [config/load-merged-config
                    (constantly (assoc-in config/default-config [:llm :backend] :codex))
                    llm/success? (constantly true)
                    llm/get-content (constantly "")
                    llm/chat (fn [_client _prompt opts]
                               (reset! captured opts)
                               {:status :success})
                    llm/chat-stream (fn [_client _prompt _on-chunk opts]
                                      (reset! captured opts)
                                      {:status :success})
                    model/resolve-llm-client-for-role (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context body-fn]
                      {:llm-result (body-fn {:dir "/tmp/fake-session"
                                             :workdir "/tmp/fake-workdir"
                                             :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                             :mcp-allowed-tools []
                                             :supervision {}
                                             :pre-session-snapshot {}})
                       :artifact nil
                       :worktree-artifacts {}
                       :context-misses nil
                       :pre-session-snapshot {}
                       :session-mode :host})]
        (try
          (core/invoke (planner/create-planner {:llm-backend codex-client})
                       {:llm-backend codex-client}
                       {:description "Plan this"})
          (catch Exception _))
        (is (some? @captured) "the planner must have called the LLM")
        (is (nil? (:model @captured)))))))

(deftest ^{:stratum 0} planner-budgets-against-the-client-model-test
  ;; The agent config's :model follows the configured backend (:claude
  ;; here); the run's client is on codex and sends no model, so the prompt
  ;; budget must not use Claude's window.
  (doseq [[label client expected]
          [["a codex client with no model" (llm/create-client {:backend :codex}) nil]
           ["a client that names its model"
            (llm/create-client {:backend :claude :model "claude-sonnet-4-6"})
            "claude-sonnet-4-6"]]]
    (testing label
      (let [budget-models (atom [])
            original      context-budget/assemble-within-budget
            agent         (with-redefs [config/load-merged-config
                                        (constantly (assoc-in config/default-config
                                                              [:llm :backend] :claude))]
                            (planner/create-planner {:llm-backend client}))]
        (with-redefs [context-budget/assemble-within-budget
                      (fn [opts]
                        (swap! budget-models conj (:model opts))
                        (original opts))
                      llm/success? (constantly true)
                      llm/get-content (constantly "")
                      llm/chat (constantly {:status :success})
                      llm/chat-stream (constantly {:status :success})
                      model/resolve-llm-client-for-role (fn [_role provided] provided)
                      artifact-session/with-session
                      (fn [_context body-fn]
                        {:llm-result (body-fn {:dir "/tmp/fake-session"
                                               :workdir "/tmp/fake-workdir"
                                               :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                               :mcp-allowed-tools []
                                               :supervision {}
                                               :pre-session-snapshot {}})
                         :artifact nil
                         :worktree-artifacts {}
                         :context-misses nil
                         :pre-session-snapshot {}
                         :session-mode :host})]
          (try
            (core/invoke agent {:llm-backend client} {:description "Plan this"})
            (catch Exception _))
          (is (seq @budget-models) "the planner must have budgeted the prompt")
          (is (every? #(= expected %) @budget-models)))))))

;; planner-submission-retry? — recovery trigger (incl. success-but-no-artifact)
(def ^{:stratum 0} ^:private submission-retry? #'planner-session/planner-submission-retry?)

;; Context-budget shedding (N12 §5)
(def ^{:stratum 0} ^:private assemble-within-budget #'planner-budget/assemble-within-budget)

(defn- ^{:stratum 0} big-file [chars]
  {:path "components/agent/src/ai/miniforge/agent/big.clj"
   :content (apply str (repeat chars \x))})

;; Mirrors codex-pin/pin-outcome's :entry (phase-software-factory).
(defn- ^{:stratum 0} codex-pin-file [content]
  {:path ".miniforge/codex-consider.md" :content content :keep-inline? true})

(defn- ^{:stratum 0} invoke-over-budget
  "Invoke a planner whose budget comes back over the window, `shed?` or
   not. Returns [result reserve-passed llm-called?]."
  [shed?]
  (let [reserve (atom nil)
        called? (atom false)
        client {:type :fake}
        agent (planner/create-planner {:llm-backend client})]
    (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                  llm/client-model (constantly "codellama-34b")
                  planner-budget/assemble-within-budget
                  (fn [_spec _files _system _model r]
                    (reset! reserve r)
                    {:user-prompt "p" :shed? shed? :over-after-shed? true
                     :est-full 9 :est-final 8 :window 5})
                  artifact-session/with-session (fn [& _] (reset! called? true) {})]
      [(core/invoke agent {:llm-backend client} {:description "Plan this"}) @reserve @called?])))

;------------------------------------------------------------------------------ Layer 1

;; Validation tests
(deftest ^{:stratum 1} validate-plan-test
  (testing "valid plan passes validation"
    (let [result (planner-plan/validate-plan valid-plan)]
      (is (:valid? result))
      (is (nil? (:errors result)))))

  (testing "minimal plan passes validation"
    (let [result (planner-plan/validate-plan minimal-plan)]
      (is (:valid? result))))

  (testing "missing required fields fails validation"
    (let [result (planner-plan/validate-plan {:plan/name "no-id"})]
      (is (not (:valid? result)))
      (is (some? (:errors result)))))

  (testing "invalid task dependencies fail validation"
    (let [bad-plan {:plan/id (random-uuid)
                    :plan/name "bad-deps"
                    :plan/tasks [{:task/id (random-uuid)
                                  :task/description "Task"
                                  :task/type :implement
                                  :task/dependencies [(random-uuid)]}]}
          result (planner-plan/validate-plan bad-plan)]
      (is (not (:valid? result)))
      (is (contains? (:errors result) :dependencies))))

  (testing "self-dependency fails validation"
    (let [task-id (random-uuid)
          self-dep-plan {:plan/id (random-uuid)
                         :plan/name "self-dep"
                         :plan/tasks [{:task/id task-id
                                       :task/description "Task"
                                       :task/type :implement
                                       :task/dependencies [task-id]}]}
          result (planner-plan/validate-plan self-dep-plan)]
      (is (not (:valid? result))))))

;------------------------------------------------------------------------------ Layer 3.75
;; Schema backward-compat & new-field tests
(deftest ^{:stratum 1} validate-plan-new-fields-test
  (testing "plan with task/component, exclusive-files, stratum validates"
    (let [plan {:plan/id (random-uuid)
                :plan/name "multi-component"
                :plan/tasks [{:task/id (random-uuid)
                              :task/description "Agent changes"
                              :task/type :implement
                              :task/component "agent"
                              :task/exclusive-files ["components/agent/src/foo.clj"]
                              :task/stratum 0}
                             {:task/id (random-uuid)
                              :task/description "Workflow changes"
                              :task/type :implement
                              :task/component "workflow"
                              :task/exclusive-files ["components/workflow/src/bar.clj"]
                              :task/stratum 0}]}
          result (planner-plan/validate-plan plan)]
      (is (:valid? result))))

  (testing "plan without new fields still validates (backward compat)"
    (let [result (planner-plan/validate-plan valid-plan)]
      (is (:valid? result))))

  (testing "invalid stratum type fails validation"
    (let [plan {:plan/id (random-uuid)
                :plan/name "bad-stratum"
                :plan/tasks [{:task/id (random-uuid)
                              :task/description "Task"
                              :task/type :implement
                              :task/stratum -1}]}
          result (planner-plan/validate-plan plan)]
      (is (not (:valid? result))))))

;; Utility tests
(deftest ^{:stratum 1} plan-summary-test
  (testing "returns plan summary"
    (let [summary (planner-plan/plan-summary valid-plan)]
      (is (uuid? (:id summary)))
      (is (string? (:name summary)))
      (is (number? (:task-count summary)))
      (is (keyword? (:complexity summary)))
      (is (number? (:risk-count summary))))))

(deftest ^{:stratum 1} planner-progress-monitor-thresholds-loaded-test
  ;; Guards the planner's total budget at the planner boundary: a
  ;; regression in prompt loading or create-planner-progress-monitor
  ;; would otherwise let :max-total-ms silently drift back to a
  ;; too-tight default. Asserts the loaded :progress-monitor opt carries
  ;; the resources/prompts/planner.edn value on the llm/chat-stream call,
  ;; the call through which a streaming CLI backend applies it (a buffered
  ;; call has its own exec timeout). It checks that the planner passes the
  ;; monitor, not that the LLM client enforces it.
  (testing "given planner.edn → :progress-monitor passed to LLM carries its total budget"
    (let [captured (atom nil)
          buffered (atom nil)
          fake-llm-client {:type :fake}
          fake-plan {:plan/id (random-uuid)
                     :plan/name "stub"
                     :plan/tasks [{:task/id (random-uuid)
                                   :task/description "t"
                                   :task/type :implement
                                   :task/acceptance-criteria ["ok"]
                                   :task/estimated-effort :small}]}]
      (with-redefs [llm/success? (constantly true)
                    llm/get-content (constantly (str "```clojure\n"
                                                     (pr-str fake-plan)
                                                     "\n```"))
                    llm/chat (fn [_client _prompt opts]
                               (reset! buffered opts)
                               {:status :success})
                    llm/chat-stream (fn [_client _prompt _on-chunk opts]
                                      (reset! captured opts)
                                      {:status :success})
                    model/resolve-llm-client-for-role
                    (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context body-fn]
                      (let [result (body-fn {:dir "/tmp/fake-session"
                                             :workdir "/tmp/fake-workdir"
                                             :mcp-config-path "/tmp/fake-session/mcp-config.json"
                                             :mcp-allowed-tools []
                                             :supervision {}
                                             :pre-session-snapshot {}})]
                        {:llm-result result
                         :artifact nil
                         :worktree-artifacts {}
                         :context-misses nil
                         :pre-session-snapshot {}
                         :session-mode :host}))]
        (let [agent (planner/create-planner {:llm-backend fake-llm-client})]
          (try
            (core/invoke agent {:llm-backend fake-llm-client
                                :title "t"
                                :description "t"
                                :intent "t"
                                :on-chunk (fn [_chunk])}
                         "build a thing")
            (catch Exception _))
          (is (nil? @buffered) "A planner given :on-chunk streams its call")
          (is (some? @captured) "LLM client should have been called")
          (let [monitor (:progress-monitor @captured)]
            (is (some? monitor)
                ":progress-monitor opt must reach the LLM client")
            (is (>= (:max-total-ms @monitor) min-total-budget-ms)
                "Total budget must be ≥ min-total-budget-ms, so a planner still writing its plan is not cut")))))))

(deftest ^{:stratum 1} planner-submission-retry-fires-on-success-without-artifact
  (testing "a CLEAN success that produced plan prose but NO artifact triggers recovery
            (the intermittent dogfood failure — previously no retry fired here)"
    (is (true? (boolean (submission-retry? {:success true} nil nil "## Plan\nTask A -> B"))))))

(deftest ^{:stratum 1} planner-submission-retry-not-on-success-without-prose
  (testing "a success with no prose content has nothing to recover — no retry"
    (is (false? (boolean (submission-retry? {:success true} nil nil ""))))
    (is (false? (boolean (submission-retry? {:success true} nil nil nil))))))

(deftest ^{:stratum 1} planner-submission-retry-still-fires-on-recoverable-error
  (testing "the original trigger survives: adaptive_timeout/cli_error with useful stdout"
    (is (true? (boolean (submission-retry?
                         {:success false :error {:stdout "plan prose" :type "cli_error"}}
                         nil nil ""))))
    (is (true? (boolean (submission-retry?
                         {:success false :error {:stdout "plan prose" :type "adaptive_timeout"}}
                         nil nil ""))))))

(deftest ^{:stratum 1} planner-submission-retry-no-fire-when-artifact-present
  (testing "an artifact (submitted or parsed) means no recovery is needed"
    (is (false? (boolean (submission-retry? {:success true} {:plan/id 1} nil "prose"))))
    (is (false? (boolean (submission-retry? {:success true} nil {:plan/id 1} "prose"))))))

(deftest ^{:stratum 1} planner-submission-retry-no-fire-on-unrecoverable-error
  (testing "an error without useful stdout or with a non-retriable type does not retry"
    (is (false? (boolean (submission-retry?
                          {:success false :error {:stdout "" :type "cli_error"}} nil nil ""))))
    (is (false? (boolean (submission-retry?
                          {:success false :error {:stdout "x" :type "other"}} nil nil ""))))))

(deftest ^{:stratum 1} test-the-plan-prompt-keeps-sheds-or-overflows-the-window
  (testing "given a model with no known window → nothing sheds and the files stay inlined"
    (let [r (assemble-within-budget "do the thing" [(big-file 100)]
                                    "system" "no-such-model" 0)]
      (is (false? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) "big.clj"))))

  (testing "given a small prompt and no reserve → it is not shed"
    ;; codellama-34b → 16384-token window; a tiny prompt fits
    (let [r (assemble-within-budget "do the thing" [(big-file 100)]
                                    "system" "codellama-34b" 0)]
      (is (false? (:shed? r)))
      (is (str/includes? (:user-prompt r) "big.clj"))))

  (testing "given a prompt resource without an inline cap → the cap is the whole
            effective window, so a prompt that fits it is not shed"
    (let [prompt-data @(var-get #'planner-prompt/planner-prompt-data)]
      (with-redefs-fn
        {#'planner-prompt/planner-window
         (context-budget/window-config (dissoc prompt-data :prompt/max-inline-window-fraction))}
        #(let [r (assemble-within-budget "do the thing" [(big-file 40000)]
                                         "system" "codellama-34b" 0)]
           (is (< (:est-full r) (:effective-window r)))
           (is (= (:effective-window r) (:inline-cap r)))
           (is (false? (:shed? r)))))))

  (testing "given files that overflow the window → the bodies shed to a manifest
            that keeps the path and the context_read hint, and the prompt fits"
    ;; ~300k chars of file content >> 16384 tokens; spec+system alone fits
    (let [r (assemble-within-budget "do the thing" [(big-file 300000)]
                                    "system" "codellama-34b" 0)]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (= 1 (:file-count r)))
      (is (< (:est-final r) (:est-full r)))
      ;; manifest keeps the path + the query-surface hint...
      (is (str/includes? (:user-prompt r) "big.clj"))
      (is (str/includes? (:user-prompt r) "context_read"))
      ;; ...but not the inlined body
      (is (not (str/includes? (:user-prompt r) (apply str (repeat 5000 \x)))))
      ;; ...and keeps the already-satisfied evidence-bundle instructions
      (is (str/includes? (:user-prompt r) ":already-satisfied"))))

  (testing "given a reserve that shrinks the effective window, and with it the
            inline cap, below the estimate → a prompt under the old cap sheds"
    ;; 2026-06-07 fix — reserve headroom for the unmeasured CLI baseline.
    ;; Sizes derive from the returned window/estimate so the test doesn't
    ;; hard-code template sizes. The planner's 0.5 inline cap applies, so
    ;; the shed threshold is half the effective window.
    (let [files      [(big-file 20000)]
          no-reserve (assemble-within-budget "do it" files "system" "codellama-34b" 0)
          window     (:window no-reserve)
          est        (:est-full no-reserve)
          ;; drop the effective window until the cap (0.5 × effective) sits
          ;; just below the estimate, kept under window/2 so it isn't clamped
          reserve    (+ (- window (* 2 est)) 1000)
          reserved   (assemble-within-budget "do it" files "system" "codellama-34b" reserve)]
      (is (false? (:shed? no-reserve)) "under the inline cap with no reserve")
      (is (true? (:shed? reserved)) "reserve shrinks the cap below the estimate")
      (is (false? (:reserve-clamped? reserved)))
      (is (= (- window reserve) (:effective-window reserved)))))

  (testing "given a reserve at or above the window → it is clamped, so not every
            prompt is over budget"
    (let [r (assemble-within-budget "do it" [(big-file 100)]
                                    "system" "codellama-34b" 999999)]
      (is (true? (:reserve-clamped? r)))
      (is (pos? (:effective-window r)) "effective window is never zeroed")
      (is (false? (:shed? r)) "a trivial prompt still fits")
      (is (false? (:over-after-shed? r)) "not forced over-budget")))

  (testing "given a :keep-inline? file (the codex pin) on the shed path → it keeps
            its body while the other files drop to the manifest"
    (let [pin (codex-pin-file "PIN-BODY-WORRIES")
          r (assemble-within-budget "do the thing" [pin (big-file 300000)]
                                    "system" "codellama-34b" 0)]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (= 2 (:file-count r)))
      (is (str/includes? (:user-prompt r) "PIN-BODY-WORRIES"))
      (is (str/includes? (:user-prompt r) "big.clj"))
      (is (not (str/includes? (:user-prompt r) (apply str (repeat 5000 \x)))))))

  (testing "given a kept body that alone overflows the window → it drops to the
            manifest instead of failing the plan"
    (let [body (apply str (repeat 300000 \z))
          pin  (codex-pin-file body)
          r    (assemble-within-budget "do the thing" [pin (big-file 100)]
                                       "system" "codellama-34b" 0)]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) "codex-consider.md"))
      (is (not (str/includes? (:user-prompt r) (apply str (repeat 5000 \z)))))))

  (testing "given a huge spec and no files → over after the shed, with nothing shed"
    (let [r (assemble-within-budget (apply str (repeat 300000 \y)) []
                                    "system" "codellama-34b" 0)]
      (is (false? (:shed? r)))
      (is (true? (:over-after-shed? r))))))

(deftest ^{:stratum 1} test-an-over-budget-plan-bails-with-planner-edns-reserve-in-catalog-text
  (testing "given a prompt over the window after shedding → no model call, the catalog's message, planner.edn's reserve"
    (let [[result reserve called?] (invoke-over-budget true)]
      (is (= 50000 reserve))
      (is (= (msg/t :planner/context-overflow-after-shed) (get-in result [:error :message])))
      (is (true? (get-in result [:error :data :context-overflow])))
      (is (false? called?))))
  (testing "given a prompt over the window with nothing to shed → the other catalog message"
    (let [[result] (invoke-over-budget false)]
      (is (= (msg/t :planner/context-overflow-nothing-to-shed) (get-in result [:error :message]))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (test/run-tests 'ai.miniforge.agent.planner-test)

  :leave-this-here)
