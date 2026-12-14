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
(ns ai.miniforge.agent.implementer-session-check-test
  "An implementer turn that the context's :execution/session-check-fn
   stops after its session reads nothing the session wrote: no file
   collection, which runs git, no recovery session, and an error that
   carries what the check returned."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.submission-recovery :as submission-recovery]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.repo-index.interface :as messages]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} session
  "An artifact session map with an empty pre-session snapshot."
  {:dir "/tmp/miniforge-artifact-test"
   :mcp-config-path "/tmp/miniforge-artifact-test/mcp-config.json"
   :artifact-path "/tmp/miniforge-artifact-test/artifact.edn"
   :pre-session-snapshot {:untracked #{} :modified #{} :deleted #{} :added #{}}})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} turn!
  "One implementer turn whose session answers with prose and no
   artifact, with `check` as :execution/session-check-fn. Returns
   [result steps]: the collection and recovery steps that ran."
  [check]
  (let [steps (atom [])
        step (fn [k] (fn [& _] (swap! steps conj k) nil))
        [logger _] (log/collecting-logger {:min-level :trace})]
    (with-redefs [artifact-session/create-session! (constantly session)
                  artifact-session/write-mcp-config! identity
                  artifact-session/read-artifact (constantly nil)
                  artifact-session/read-context-misses (constantly nil)
                  artifact-session/cleanup-session! (constantly nil)
                  budget/resolve-cost-budget-usd (constantly 1.0)
                  llm/chat (constantly {:success true :content "I would rename foo." :tokens 1
                                        :cost-usd 0.0 :tools-called []})
                  llm/success? :success
                  llm/get-content :content
                  file-artifacts/collect-worktree-files (step :collect-worktree)
                  file-artifacts/collect-written-files (step :collect-written)
                  submission-recovery/run-recovery-session (step :recovery)]
      [(@#'implementer/invoke-with-llm nil "prompt" "system" {}
         {:execution/session-check-fn check} nil logger [] {})
       @steps])))

(deftest ^{:stratum 1} the-check-is-called-after-the-session-test
  (testing "a check that stops the turn only once the session has run: the turn stops, nothing collected, no recovery"
    (let [ran? (atom false)
          steps (atom [])
          step (fn [k] (fn [& _] (swap! steps conj k) nil))
          [logger _] (log/collecting-logger {:min-level :trace})
          result (with-redefs [artifact-session/create-session! (constantly session)
                               artifact-session/write-mcp-config! identity
                               artifact-session/read-artifact (constantly nil)
                               artifact-session/read-context-misses (constantly nil)
                               artifact-session/cleanup-session! (constantly nil)
                               budget/resolve-cost-budget-usd (constantly 1.0)
                               llm/chat (fn [& _]
                                          (reset! ran? true)
                                          {:success true :content "I would rename foo." :tokens 1
                                           :cost-usd 0.0 :tools-called []})
                               llm/success? :success
                               llm/get-content :content
                               file-artifacts/collect-worktree-files (step :collect-worktree)
                               file-artifacts/collect-written-files (step :collect-written)
                               submission-recovery/run-recovery-session (step :recovery)]
                   (@#'implementer/invoke-with-llm nil "prompt" "system" {}
                     {:execution/session-check-fn #(when @ran? {:changed ["core.fsmonitor"]})}
                     nil logger [] {}))]
      (is (true? @ran?))
      (is (= [] @steps))
      (is (= {:changed ["core.fsmonitor"]} (get-in result [:error :data :session-check]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} stopped-turn-reads-nothing-test
  (testing "a check that stops the turn: nothing collected, no recovery, an error with the check's result"
    (let [[result steps] (turn! (constantly {:changed ["core.fsmonitor"]}))]
      (is (= [] steps))
      (is (= :error (:status result)))
      (is (= (messages/t :error/session-stopped) (get-in result [:error :message])))
      (is (= {:changed ["core.fsmonitor"]} (get-in result [:error :data :session-check])))))
  (testing "a check that lets it go on: the files are collected and the prose-only turn gets a recovery session"
    (is (= #{:collect-worktree :collect-written :recovery}
           (set (second (turn! (constantly nil))))))))
