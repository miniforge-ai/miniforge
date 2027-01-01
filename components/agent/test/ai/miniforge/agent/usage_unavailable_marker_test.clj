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
(ns ai.miniforge.agent.usage-unavailable-marker-test
  "Every agent result path keeps the `:usage-unavailable?` mark of an LLM
   call that ran but reported no usage, so its tokens stay a lower bound
   rather than a measured count (#2378), and reports the tokens and cost
   of every call it made (#2945)."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.curator :as curator]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.planner :as planner]
   [ai.miniforge.agent.releaser :as releaser]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.reviewer :as reviewer]
   [ai.miniforge.agent.reviewer.artifact :as reviewer-artifact]
   [ai.miniforge.agent.reviewer.llm-response :as llm-response]
   [ai.miniforge.agent.tester :as tester]
   [ai.miniforge.agent.submission-recovery :as submission-recovery]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unreported-failure
  "A normalized LLM result whose call ran, failed, and reported no usage."
  {:llm-error {:message "cancelled"} :tokens 0 :usage-unavailable? true})

(deftest ^{:stratum 0} a-recovery-turn-with-no-artifact-keeps-the-mark-test
  (testing "the no-artifact recovery sentinel carries the recovery turn's mark"
    (with-redefs [submission-recovery/run-recovery-session
                  (fn [& _] {:llm-result {:success false :content ""
                                          :error {:message "cancelled"}
                                          :usage-unavailable? true}
                             :artifact nil
                             :worktree-artifacts {}
                             :session-mode :host
                             :pre-session-snapshot {:untracked #{} :modified #{}
                                                    :deleted #{} :added #{}}})
                  file-artifacts/collect-written-files (fn [_ _] nil)
                  file-artifacts/collect-worktree-files (fn [_ _] nil)]
      (let [[logger _] (log/collecting-logger {:min-level :trace})
            sentinel (@#'implementer/recover-implementer-submission
                      {:llm-client nil :config {} :context {}
                       :on-chunk nil :working-dir nil
                       :effective-system-prompt "s"
                       :input {} :normalized {:response {:success true}
                                              :content "prose"}
                       :logger logger})]
        (is (true? (get sentinel :ai.miniforge.agent.implementer/no-recovered-artifact?)))
        (is (true? (get-in sentinel [:recovery-normalized :usage-unavailable?])))))))

(defn- ^{:stratum 0} invoke-with-turns
  "Run the implementer's LLM turn on `primary`, with an empty worktree and
   a submission-recovery turn answering `recovery` and no artifact. A
   function `recovery` runs as the recovery session itself."
  [primary recovery]
  (let [[logger _] (log/collecting-logger {:min-level :trace})
        session {:dir "/tmp/miniforge-artifact-test"
                 :mcp-config-path "/tmp/miniforge-artifact-test/mcp-config.json"
                 :artifact-path "/tmp/miniforge-artifact-test/artifact.edn"
                 :pre-session-snapshot {:untracked #{} :modified #{} :deleted #{} :added #{}}}]
    (with-redefs [artifact-session/create-session! (fn [& _] session)
                  artifact-session/write-mcp-config! identity
                  artifact-session/read-artifact (constantly nil)
                  artifact-session/read-context-misses (constantly nil)
                  artifact-session/cleanup-session! (constantly nil)
                  budget/resolve-cost-budget-usd (fn [& _] 1.0)
                  llm/chat (fn [& _] primary)
                  submission-recovery/run-recovery-session
                  (if (fn? recovery)
                    recovery
                    (fn [& _] {:llm-result recovery :artifact nil :worktree-artifacts {}
                               :session-mode :host
                               :pre-session-snapshot (:pre-session-snapshot session)}))
                  file-artifacts/collect-written-files (fn [_ _] nil)
                  file-artifacts/collect-worktree-files (fn [_ _] nil)]
      (@#'implementer/invoke-with-llm nil "prompt" "system" {} {} nil logger [] {}))))

(def ^{:stratum 0 :private true} submitted-plan
  "A plan a planner session submitted."
  {:plan/id (random-uuid) :plan/name "p" :plan/tasks []})

(defn- ^{:stratum 0} invoke-planner
  "Run the planner on sessions that answer `turns` in order, each
   `[llm-result artifact]`: the first turn, then any recovery turn."
  [turns]
  (let [client {:type :fake}
        remaining (atom turns)]
    (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                  artifact-session/with-session
                  (fn [_context _body-fn]
                    (let [[llm-result artifact] (first @remaining)]
                      (swap! remaining rest)
                      {:llm-result llm-result
                       :artifact artifact
                       :worktree-artifacts {}
                       :context-misses nil
                       :pre-session-snapshot {}
                       :session-mode :host}))]
      (core/invoke (planner/create-planner {:llm-backend client})
                   {:llm-backend client} {:description "Plan this"}))))

(defn- ^{:stratum 0} invoke-tester
  "Run the tester on one turn that submitted a test file, or none when
   `submitted?` is false, its LLM call answering `llm-result`."
  [llm-result & {:keys [submitted?] :or {submitted? true}}]
  (let [client {:type :fake}]
    (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                  artifact-session/with-session
                  (fn [_context _body-fn]
                    {:llm-result llm-result
                     :artifact (when submitted?
                                 {:test/id (random-uuid)
                                  :test/files [{:path "test/a_test.clj"
                                                :content "(ns a-test)"}]
                                  :test/type :unit})
                     :worktree-artifacts {}
                     :context-misses nil
                     :pre-session-snapshot {}
                     :session-mode :host})]
      (core/invoke (tester/create-tester {:llm-backend client})
                   {:llm-backend client}
                   {:code {:code/files [{:path "src/a.clj" :content "(ns a)"}]}}))))

(def ^{:stratum 0} approval
  "```clojure\n{:review/decision :approved :review/summary \"ok\" :review/issues []}\n```")

(def ^{:stratum 0} empty-rejection
  "A rejection that names no blocking finding, which is asked for again."
  "```clojure\n{:review/decision :rejected :review/summary \"no\" :review/issues []}\n```")

(defn- ^{:stratum 0} invoke-reviewer
  "Run the reviewer on LLM calls that answer `responses` in order, which
   it must use up."
  [& responses]
  (let [remaining (atom responses)]
    (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                  llm/chat (fn [& _] (ffirst (swap-vals! remaining rest)))]
      (let [result (core/invoke (reviewer/create-reviewer {:llm-backend {:type :fake} :gates []})
                                {} {:artifact/id (random-uuid)
                                    :task/scope ["src"]
                                    :artifact/content {:code/files [{:path "src/a.clj" :content "(ns a)" :action :create}]}})]
        (is (empty? @remaining) "every call was made")
        result))))

(defn- ^{:stratum 0} invoke-releaser
  "Run the releaser on one turn whose LLM call answers `llm-result`."
  [llm-result]
  (let [client {:type :fake}]
    (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                  artifact-session/with-session (fn [& _] {:llm-result llm-result :worktree-artifacts {}})]
      (core/invoke (releaser/create-releaser {:llm-backend client}) {:llm-backend client} {}))))

(defn- ^{:stratum 0} spend
  "What `result` says its calls spent."
  [result]
  (select-keys (:metrics result) [:tokens :cost-usd :usage-unavailable? :cost-unavailable?]))

(defn- ^{:stratum 0} close?
  "True when doubles `a` and `b` agree to 1e-9."
  [a b]
  (< (Math/abs (- (double a) (double b))) 1e-9))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} error-response-keeps-the-mark-test
  (testing "the shared error helper (planner, tester, implementer) carries it into :metrics"
    (is (true? (get-in (result-boundary/error-response unreported-failure "failed")
                       [:metrics :usage-unavailable?]))))
  (testing "a measured failure carries no mark"
    (is (not (contains? (:metrics (result-boundary/error-response
                                   {:llm-error {:message "x"} :tokens 40} "failed"))
                        :usage-unavailable?)))))

(deftest ^{:stratum 1} reviewer-timeout-keeps-the-mark-test
  (testing "the reviewer's timeout path rebuilds :metrics and keeps the mark"
    (let [[logger _] (log/collecting-logger)
          result (reviewer-artifact/timeout-only-error-result
                  logger unreported-failure nil {:decision :rejected}
                  {:passed 0 :failed 0 :total 0} 5 0 nil "review timed out")]
      (is (true? (get-in result [:metrics :usage-unavailable?]))))))

(deftest ^{:stratum 1} a-priced-turn-with-an-unreported-turn-leaves-the-cost-incomplete-test
  (testing "priced primary, unreported recovery with no artifact: cost is a lower bound"
    (let [result (invoke-with-turns
                  {:success true :content "I would change core.clj like so." :tokens 900
                   :cost-usd 0.5}
                  {:success false :content "" :error {:message "cancelled"}
                   :usage-unavailable? true})]
      (is (true? (get-in result [:metrics :usage-unavailable?])))
      (is (true? (get-in result [:metrics :cost-unavailable?])))))
  (testing "both turns reported their usage and cost: no mark"
    (let [result (invoke-with-turns
                  {:success true :content "I would change core.clj like so." :tokens 900
                   :cost-usd 0.5}
                  {:success false :content "" :error {:message "no files"} :tokens 40
                   :cost-usd 0.01})]
      (is (not (contains? (:metrics result) :cost-unavailable?))))))

(deftest ^{:stratum 1} a-recovery-turn-with-no-artifact-adds-its-spend-test
  (let [primary {:success true :content "I would change core.clj like so." :tokens 900
                 :cost-usd 0.5}]
    (testing "both turns' tokens and cost are in the total"
      (let [result (invoke-with-turns primary {:success false :content ""
                                               :error {:message "no files"}
                                               :tokens 40 :cost-usd 0.01})]
        (is (= 940 (get-in result [:metrics :tokens])))
        (is (close? 0.51 (get-in result [:metrics :cost-usd])))
        (is (not (contains? (:metrics result) :cost-unavailable?)))))
    (testing "a reported recovery cost with unknown usage is added and stays exact"
      (let [result (invoke-with-turns primary {:success false :content ""
                                               :error {:message "cancelled"}
                                               :cost-usd 0.2 :usage-unavailable? true})]
        (is (close? 0.7 (get-in result [:metrics :cost-usd])))
        (is (true? (get-in result [:metrics :usage-unavailable?])))
        (is (not (contains? (:metrics result) :cost-unavailable?)))))
    (testing "an unpriced recovery turn leaves the two-turn cost incomplete"
      (let [result (invoke-with-turns primary {:success false :content ""
                                               :error {:message "no files"} :tokens 40})]
        (is (= 940 (get-in result [:metrics :tokens])))
        (is (true? (get-in result [:metrics :cost-unavailable?])))))
    (testing "a refused recovery stays the refusal, with the first turn's spend; the curator returns it uncollected"
      (let [result (invoke-with-turns primary {:success false :error {:type "session-files-refused"}})]
        (is (artifact-session/session-refused? result) (pr-str (:error result)))
        (is (= 900 (get-in result [:metrics :tokens])))
        (is (close? 0.5 (get-in result [:metrics :cost-usd])))
        (is (not (contains? (:metrics result) :cost-unavailable?)) "the refused turn spent nothing")
        (is (= result (curator/curate-implement-output {:implementer-result result :worktree-path "/nonexistent"})))))))

(deftest ^{:stratum 1} a-recovery-turn-that-throws-keeps-the-primary-spend-test
  (testing "an interrupted recovery fails the turn but keeps the primary's measured spend"
    (let [result (invoke-with-turns
                  {:success true :content "I would change core.clj like so." :tokens 900
                   :cost-usd 0.5}
                  (fn [& _] (throw (InterruptedException. "watchdog"))))]
      (is (= :error (:status result)))
      (is (= "watchdog" (get-in result [:error :message])) "the throw is the error")
      (is (= "java.lang.InterruptedException"
             (get-in result [:error :data :exception/class])))
      (is (= 900 (get-in result [:metrics :tokens])))
      (is (= 0.5 (get-in result [:metrics :cost-usd])))
      (is (true? (get-in result [:metrics :usage-unavailable?])))
      (is (true? (get-in result [:metrics :cost-unavailable?]))))))

(deftest ^{:stratum 1} a-response-cost-marker-reaches-the-metrics-test
  (testing "a response whose cost covers only part of the call marks the turn's cost"
    (let [result (invoke-with-turns
                  {:success true :content "I would change core.clj like so." :tokens 900
                   :cost-usd 0.5 :cost-unavailable? true}
                  {:success false :content "" :error {:message "no files"} :tokens 40
                   :cost-usd 0.01})]
      (is (true? (get-in result [:metrics :cost-unavailable?])))))
  (testing "the shared error helper carries it"
    (is (true? (get-in (result-boundary/error-response
                        {:llm-error {:message "x"} :tokens 10 :cost-usd 0.02
                         :cost-unavailable? true}
                        "failed")
                       [:metrics :cost-unavailable?])))))

(deftest ^{:stratum 1} planner-metrics-keep-the-mark-test
  (testing "given a planner turn that reported no usage → its metrics mark the tokens a lower bound"
    (let [result (invoke-planner [[{:success true :content "" :usage-unavailable? true}
                                   submitted-plan]])]
      (is (= :success (:status result)))
      (is (true? (get-in result [:metrics :usage-unavailable?])))))
  (testing "given a first turn with no plan and a recovery turn that reported no usage → the mark"
    (let [result (invoke-planner [[{:success true :content "The plan has one task." :tokens 10} nil]
                                  [{:success true :content "" :usage-unavailable? true}
                                   submitted-plan]])]
      (is (= :success (:status result)) (pr-str (:error result)))
      (is (= 10 (get-in result [:metrics :tokens])))
      (is (true? (get-in result [:metrics :usage-unavailable?])))))
  (testing "given a planner turn that reported its usage → no mark"
    (let [result (invoke-planner [[{:success true :content "" :tokens 40} submitted-plan]])]
      (is (= 40 (get-in result [:metrics :tokens])))
      (is (not (contains? (:metrics result) :usage-unavailable?))))))

(deftest ^{:stratum 1} tester-metrics-keep-the-mark-test
  (testing "given a tester turn that reported no usage → its metrics mark the tokens a lower bound"
    (let [result (invoke-tester {:success true :content "" :usage-unavailable? true})]
      (is (= :success (:status result)))
      (is (true? (get-in result [:metrics :usage-unavailable?])))))
  (testing "given a tester turn that reported its usage → no mark"
    (let [result (invoke-tester {:success true :content "" :tokens 40})]
      (is (= 40 (get-in result [:metrics :tokens])))
      (is (not (contains? (:metrics result) :usage-unavailable?))))))

(deftest ^{:stratum 1} reviewer-metrics-hold-every-call-test
  (testing "given one review → its spend, and its marks"
    (is (= {:tokens 40 :cost-usd 0.5} (spend (invoke-reviewer {:success true :content approval :tokens 40 :cost-usd 0.5}))))
    (is (= {:tokens 40 :cost-usd 0.5 :cost-unavailable? true}
           (spend (invoke-reviewer {:success true :content approval :tokens 40 :cost-usd 0.5 :cost-unavailable? true}))))
    (is (= {:tokens 0 :usage-unavailable? true :cost-unavailable? true}
           (spend (invoke-reviewer {:success true :content approval :usage-unavailable? true})))))
  (testing "given a review asked for again → both calls' spend and marks, whether the second review is used or not"
    (doseq [[answer decision] [[approval :approved] [empty-rejection :rejected]]
            :let [result (invoke-reviewer {:success true :content empty-rejection :usage-unavailable? true}
                                          {:success true :content answer :tokens 7 :cost-usd 0.25})]]
      (is (= decision (get-in result [:output :review/decision])))
      (is (= {:tokens 7 :cost-usd 0.25 :usage-unavailable? true :cost-unavailable? true} (spend result)))))
  (testing "given two answers that do not parse → the error holds both calls' spend"
    (let [result (invoke-reviewer {:success true :content "prose" :tokens 5 :cost-usd 0.5}
                                  {:success true :content "prose" :usage-unavailable? true})]
      (is (= :error (:status result)))
      (is (= {:tokens 5 :cost-usd 0.5 :usage-unavailable? true :cost-unavailable? true} (spend result))))))

(deftest ^{:stratum 1} a-split-review-asked-for-again-keeps-its-spend-test
  (testing "given a second rejection that names no finding → no review for the enumeration retry, and what every session spent"
    (with-redefs [llm/chat (fn [& _] {:success true :content empty-rejection :tokens 7 :cost-usd 0.25})]
      (is (= {:parsed-content nil :tokens 14 :cost-usd 0.5}
             (select-keys (llm-response/only-well-formed
                           (@#'reviewer/recover-review-across-sessions
                            {} {:type :fake} ["s1" "s2"] nil "prompt" nil))
                          [:parsed-content :tokens :cost-usd]))))))

(deftest ^{:stratum 1} planner-metrics-hold-both-turns-test
  (let [no-plan [{:success true :content "The plan has one task." :tokens 10 :cost-usd 0.5 :cost-unavailable? true} nil]]
    (testing "given a plan → the turn's cost"
      (is (= {:tokens 40 :cost-usd 0.25}
             (spend (invoke-planner [[{:success true :content "" :tokens 40 :cost-usd 0.25} submitted-plan]])))))
    (testing "given a plan only on the second turn → both turns' spend and marks"
      (is (= {:tokens 50 :cost-usd 0.75 :cost-unavailable? true}
             (spend (invoke-planner [no-plan [{:success true :content "" :tokens 40 :cost-usd 0.25} submitted-plan]])))))
    (testing "given a second turn that failed → both turns' spend and marks"
      (let [result (invoke-planner [no-plan [{:success false :error {:message "cut off"} :tokens 40 :cost-usd 0.25} nil]])]
        (is (= :error (:status result)))
        (is (= {:tokens 50 :cost-usd 0.75 :cost-unavailable? true} (spend result)))))))

(deftest ^{:stratum 1} tester-and-releaser-metrics-hold-the-call-test
  (let [partly-priced {:success true :content "prose" :tokens 40 :cost-usd 0.5 :cost-unavailable? true}
        spent {:tokens 40 :cost-usd 0.5 :cost-unavailable? true}
        release "```clojure\n{:release/branch-name \"b\" :release/commit-message \"c\" :release/pr-title \"t\" :release/pr-description \"d\"}\n```"]
    (testing "given a tester turn → its spend and mark, whether it gives tests or not"
      (doseq [[submitted? status] [[true :success] [false :error]]
              :let [result (invoke-tester partly-priced :submitted? submitted?)]]
        (is (= status (:status result)))
        (is (= spent (spend result)))))
    (testing "given a releaser turn → its spend and mark, whether its answer parses or not"
      (doseq [[content status] [[release :success] ["prose" :error]]
              :let [result (invoke-releaser (assoc partly-priced :content content))]]
        (is (= status (:status result)) (pr-str (:error result)))
        (is (= spent (spend result)))))))
