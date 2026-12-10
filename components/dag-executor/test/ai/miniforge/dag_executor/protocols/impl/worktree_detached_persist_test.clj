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
(ns ai.miniforge.dag-executor.protocols.impl.worktree-detached-persist-test
  "A run launched from a detached checkout records its branch as \"HEAD\".
   Persisting bundles from the commit the worktree was cut from, so the
   task's work is found and bundled. \"HEAD\" resolved inside the task
   worktree is the task's own HEAD, so nothing would ever be ahead of it."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.dag-executor.host-git-fixtures :as fixtures]
            [ai.miniforge.dag-executor.protocols.executor :as proto]
            [ai.miniforge.dag-executor.protocols.impl.worktree.executor :as worktree-executor]
            [ai.miniforge.dag-executor.result :as result])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private detached-branch
  "What `git rev-parse --abbrev-ref HEAD` reports for a detached checkout,
   and so the branch a run launched from one hands its environment."
  "HEAD")

(defn- ^{:stratum 0} detached-host!
  "A host checkout with a few commits, detached at its tip."
  [dir]
  (.mkdirs (File. (str dir)))
  (fixtures/init-host-repo! dir)
  (fixtures/git! dir "checkout" "--quiet" "--detach")
  dir)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} detached-run-persists-the-task-work-test
  (let [root     (fixtures/temp-dir!)
        host     (detached-host! (str (File. root "host")))
        executor (worktree-executor/create-worktree-executor
                  {:base-path (str (File. root "worktrees"))})]
    (try
      (let [env      (result/unwrap (proto/acquire-environment!
                                     executor (random-uuid)
                                     {:repo-path host :branch detached-branch}))
            {:keys [base-sha base-branch worktree-path]} (:metadata env)]
        (testing "given a detached host → the worktree is cut from its tip"
          (is (= detached-branch base-branch))
          (is (= (fixtures/sha-at host "HEAD") base-sha)))
        (spit (str (File. (str worktree-path) "work.txt")) "task work\n")
        (let [persisted (result/unwrap
                         (proto/persist-workspace!
                          executor (:environment-id env)
                          {:base-branch base-branch
                           :base-sha    base-sha
                           :archive-dir (str (File. root "archive"))
                           :task-id     "task-detached"
                           :message     "implement phase completed"}))]
          (testing "given the recorded fork commit → the task's commit is bundled"
            (is (true? (:persisted? persisted)))
            (is (= 1 (:commits-ahead persisted)))
            (is (.exists (File. (str (:bundle-path persisted))))))))
      (finally
        (fixtures/delete-tree! root)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.worktree-detached-persist-test)
  :leave-this-here)
