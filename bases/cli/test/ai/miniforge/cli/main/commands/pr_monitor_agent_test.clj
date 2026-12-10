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
(ns ai.miniforge.cli.main.commands.pr-monitor-agent-test
  "The PR monitor's generate-fn answers both ways the monitor calls it,
   and --trusted-authors parses to a set of logins."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.cli.main.commands.pr-monitor-agent :as sut]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.monitor-fix-guard :as fix-guard]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.task-executor.interface :as task-executor]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} generate-fn
  "monitor-generate-fn with `client` for both fixes and prompts."
  [client]
  (sut/monitor-generate-fn client client))

(defn- ^{:stratum 0} echo-fix-fn
  "task-executor/create-generate-fn stub whose generate-fn echoes the
   task and context it was called with as the artifact."
  [& _]
  (fn [task ctx] {:artifact {:task task :ctx ctx} :tokens 1}))

(deftest ^{:stratum 0} parse-trusted-authors-test
  (testing "comma-separated logins become a set; blanks and repeats drop"
    (is (= #{"jane" "bob"} (sut/parse-trusted-authors "jane, bob,,jane"))))
  (testing "an absent flag trusts no extra logins"
    (is (= #{} (sut/parse-trusted-authors nil)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} prompt-arity-returns-model-text-test
  (testing "one argument, completion-only backend: the monitor gets the model's text"
    (with-redefs [task-executor/create-generate-fn echo-fix-fn
                  llm/client-backend (constantly :anthropic-api)]
      (is (= "change-request"
             ((generate-fn (llm/mock-client {:output "change-request"})) "classify this"))))))

(deftest ^{:stratum 1} prompt-arity-returns-nil-on-failure-test
  (testing "a failed model call yields nil, which the classifier treats as no answer"
    (with-redefs [task-executor/create-generate-fn echo-fix-fn
                  llm/client-backend (constantly :anthropic-api)]
      (is (nil? ((generate-fn (llm/mock-client {:output "boom" :exit 1})) "classify this"))))))

(deftest ^{:stratum 1} prompt-arity-skips-agent-backends-test
  (testing "one argument, agent backend: nil, and the agent is never called"
    (let [called (atom false)]
      (with-redefs [task-executor/create-generate-fn echo-fix-fn
                    llm/chat (fn [& _] (reset! called true) {:success true :content "x"})]
        (doseq [backend [:claude :codex :cursor :opencode]]
          (with-redefs [llm/client-backend (constantly backend)]
            (is (nil? ((generate-fn (llm/mock-client {})) "classify this")) (name backend)))))
      (is (false? @called)))))

(deftest ^{:stratum 1} task-arity-runs-the-implementer-test
  (testing "two arguments: the fix task goes to the task-executor generate-fn"
    (with-redefs [task-executor/create-generate-fn echo-fix-fn]
      (let [task {:task/id "t" :task/type :fix :description "Address review feedback"}
            result ((generate-fn (llm/mock-client {})) task {:worktree-path "/repo"})]
        (is (= task (get-in result [:artifact :task])))
        (is (= "/repo" (get-in result [:artifact :ctx :worktree-path])))))))

(deftest ^{:stratum 1} fix-session-runs-in-the-monitor-worktree-test
  (testing "a change request's implementer session is created in the monitor's worktree, not the process's cwd"
    (let [worktree (System/getProperty "java.io.tmpdir")
          workdir (atom :not-created)
          monitor (atom {:config {:worktree-path worktree :generate-fn (generate-fn (llm/mock-client {}))}})]
      ;; The stubbed session stops the attempt before the agent runs or anything is written.
      (with-redefs [fix-guard/checked-out-branch (constantly {:branch "feat/x" :sha "c1"})
                    fix-guard/dirty? (constantly false)
                    state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [_ _ pr-budget f & _] (f pr-budget))
                    session/create-session! (fn [opts] (reset! workdir (:workdir opts)) (throw (ex-info "stop" {})))]
        (handlers/handle-change-request monitor {:pr/number 7 :pr/branch "feat/x" :pr/sha "c1"}
                                        {:comment {:comment/id 1 :comment/body "Rename foo"}}))
      (is (= worktree @workdir)))))

(deftest ^{:stratum 1} http-prompts-get-the-policy-model-test
  (testing "anthropic-api with no llm.model: prompts carry the agent policy's model"
    (let [seen (atom nil)]
      (with-redefs [config/load-merged-config (constantly {:llm {:backend :anthropic-api}})
                    context/create-llm-client (fn [& _] (llm/create-client {:backend :anthropic-api}))
                    task-executor/create-generate-fn echo-fix-fn
                    llm/chat (fn [client _] (reset! seen client) {:success true :content "question"})]
        (is (= "question" ((:generate-fn (sut/monitor-agent-opts {})) "classify this")))
        (is (= :anthropic-api (llm/client-backend @seen)))
        (is (not (str/blank? (llm/client-model @seen))))))))
