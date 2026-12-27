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
(ns ai.miniforge.agent.session-refusal-terminal-test
  "The refusal of a governed session whose session files were not written is
   terminal: a refused role and the recovery turn's normalization return no
   artifact or file already in the worktree, and the implement curator
   collects none."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.curator :as curator]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.implementer.collect :as impl-collect]
   [ai.miniforge.agent.planner :as planner]
   [ai.miniforge.agent.tester :as tester]
   [ai.miniforge.llm.interface :as llm]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stale-plan
  "A valid plan left in `.miniforge/plan.edn` by an earlier run."
  "{:plan/id \"550e8400-e29b-41d4-a716-446655440000\" :plan/name \"stale\" :plan/tasks []}")

(def ^{:stratum 0} stale-tests
  "A valid test artifact left in `.miniforge/verify.edn` by an earlier run."
  (str "{:test/id \"550e8400-e29b-41d4-a716-446655440001\" :test/type :unit"
       " :test/files [{:path \"test/stale_test.clj\" :content \"(ns stale-test)\"}]}"))

(def ^{:stratum 0} stale-code
  "A code artifact left in `.miniforge/implement.edn` by an earlier run."
  "{:code/files [{:path \"work.clj\" :content \"(ns work)\" :action :create}]}")

(def ^{:stratum 0} refusal
  "What a refused session returns, reduced to the error type."
  {:success false :error {:type "session-files-refused" :message "refused"}})

(defn- ^{:stratum 0} git-worktree!
  "A new git repository."
  []
  (let [wt (str (fs/create-temp-dir {:prefix "refusal-wt-"}))]
    (assert (zero? (:exit (shell/sh "git" "init" "-q" wt))) "git init failed")
    wt))

(defn- ^{:stratum 0} write-file!
  "Write `content` to `rel` under `wt`, making its directories."
  [wt rel content]
  (let [f (fs/path wt rel)]
    (fs/create-dirs (fs/parent f))
    (spit (str f) content)))

(defn- ^{:stratum 0} counting-client
  "A Claude client whose CLI only counts its calls."
  [calls]
  (llm/create-client {:backend :claude
                      :exec-fn (fn [& _] (swap! calls inc) {:out "" :err "" :exit 0})}))

(defn- ^{:stratum 0} run-in-worktree
  "Stand-in for the executor's exec function: runs `command` in `workdir`."
  [_executor _env-id command {:keys [workdir]}]
  (let [{:keys [exit out err]} (shell/sh "sh" "-c" command :dir workdir)]
    {:ok? true :data {:exit-code exit :stdout out :stderr err}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-refused-run
  "Invoke `make-agent`'s agent on `input` in a governed run over a worktree
   holding `files`, whose session files cannot be written; call `check` with
   the result, the worktree and the agent CLI's call count."
  [make-agent files input check]
  (let [wt (git-worktree!)
        calls (atom 0)
        client (counting-client calls)
        ;; `files` are written once the session has started, so they read as
        ;; written by it: only the refusal keeps them unread.
        refuse! (fn [& _]
                  (run! (fn [[rel content]] (write-file! wt rel content)) files)
                  {:ok? false :error {:message "no pod"}})]
    (try
      (check (core/invoke (make-agent client)
                          {:llm-backend client
                           :execution/worktree-path wt
                           :execution/mode :governed
                           :execution/executor ::executor
                           :execution/environment-id "env-1"
                           :execution/capsule-workdir wt
                           :execution/execute-fn run-in-worktree
                           :execution/write-session-files-fn refuse!}
                          input)
             wt
             @calls)
      (finally
        (fs/delete-tree wt)))))

(deftest ^{:stratum 1} a-refused-recovery-turn-collects-no-files-test
  (testing "the submission-recovery normalization, over a worktree with a new file"
    (let [wt (git-worktree!)]
      (try
        (write-file! wt "work.clj" "(ns work)\n")
        (let [result (impl-collect/normalize-implementer-result
                      {:llm-result refusal :worktree-artifacts {} :session-mode :host}
                      {}
                      wt)]
          (is (nil? (:structured-artifact result)))
          (is (nil? (:artifact-source result))))
        (finally
          (fs/delete-tree wt))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-refused-role-returns-the-refusal-test
  (testing "the planner, with a valid plan already in .miniforge/plan.edn"
    (with-refused-run #(planner/create-planner {:llm-backend %})
      {".miniforge/plan.edn" stale-plan}
      {:description "Plan this"}
      (fn [result _ calls]
        (is (session/allowlist-refused? result) (pr-str result))
        (is (= :error (:status result)))
        (is (zero? calls)))))

  (testing "the tester, with a valid test artifact already in .miniforge/verify.edn"
    (with-refused-run #(tester/create-tester {:llm-backend %})
      {".miniforge/verify.edn" stale-tests}
      {:code {:code/id (random-uuid)
              :code/files [{:path "src/work.clj" :content "(ns work)" :action :create}]}}
      (fn [result _ calls]
        (is (session/allowlist-refused? result) (pr-str result))
        (is (= :error (:status result)))
        (is (zero? calls)))))

  (testing "the implementer, with .miniforge/implement.edn and a changed file in the worktree; the curator then returns its refusal"
    (with-refused-run #(implementer/create-implementer {:llm-backend %})
      {".miniforge/implement.edn" stale-code "work.clj" "(ns work)\n"}
      {:task/description "Implement work" :task/type :implement}
      (fn [result wt calls]
        (is (session/allowlist-refused? result) (pr-str result))
        (is (= :error (:status result)))
        (is (zero? calls))
        (is (= result (curator/curate-implement-output {:implementer-result result
                                                        :worktree-path wt}))
            "the curator collects nothing for a refused turn")))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.agent.session-refusal-terminal-test)
  :leave-this-here)
