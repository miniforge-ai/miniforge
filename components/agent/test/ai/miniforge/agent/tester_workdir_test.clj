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
(ns ai.miniforge.agent.tester-workdir-test
  "The tester's agent CLI starts in the task worktree. The tester asks the
   CLI to write test files by relative path; before, the CLI started in the
   JVM's working directory, so those files landed there. A stub CLI, a real
   `sh` child process started the way the LLM client starts one (in the
   request's `:workdir`, else in the JVM's working directory), writes one
   file by a relative path. It must land in the worktree, and nothing in the
   JVM's working directory. Under Cursor the tester is no longer refused."
  (:require
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.tester :as tester]
   [ai.miniforge.llm.interface :as llm]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} code-artifact
  "The code the tester is asked to test."
  {:code/id (random-uuid)
   :code/files [{:path "src/work.clj" :content "(ns work)" :action :create}]})

(defn- ^{:stratum 0} stub-cli
  "An exec-fn standing in for the agent CLI. It runs `sh` as a child process
   in the request's `:workdir`, or in the JVM's working directory when there
   is none, and writes `rel` there by relative path. Each call's options are
   recorded in `calls`."
  [rel calls]
  (fn [_cmd & [opts]]
    (swap! calls conj opts)
    (let [run (shell/sh "sh" "-c" (str "printf x > " rel) :dir (:workdir opts))]
      {:out "" :err (:err run) :exit (:exit run)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-tester!
  "Invoke the tester on the git worktree `wt` with a `backend` client whose
   CLI is `exec-fn`."
  [backend wt exec-fn]
  (let [client (llm/create-client {:backend backend :exec-fn exec-fn})]
    (core/invoke (tester/create-tester {:llm-backend client})
                 {:llm-backend client :execution/worktree-path wt}
                 {:code code-artifact})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-relative-write-lands-in-the-worktree-test
  (doseq [backend [:claude :cursor]]
    (testing (str backend ": the CLI runs once, in the worktree, and writes nothing in the JVM's working directory")
      (let [wt (str (fs/create-temp-dir {:prefix "tester-wt-"}))
            rel (str "tester-workdir-" (random-uuid) ".txt")
            in-cwd (fs/path (System/getProperty "user.dir") rel)
            calls (atom [])]
        (try
          (shell/sh "git" "init" "-q" wt)
          (run-tester! backend wt (stub-cli rel calls))
          (is (= 1 (count @calls)) "a Cursor refusal would skip the CLI")
          (is (fs/exists? (fs/path wt rel)))
          (is (not (fs/exists? in-cwd)))
          (finally
            (fs/delete-if-exists in-cwd)
            (fs/delete-tree wt)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.agent.tester-workdir-test)
  :leave-this-here)
