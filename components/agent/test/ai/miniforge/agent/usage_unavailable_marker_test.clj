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
   rather than a measured count (#2378)."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.reviewer.artifact :as reviewer-artifact]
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
        (is (true? (get-in result [:metrics :cost-unavailable?])))))))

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
