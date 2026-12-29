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
(ns ai.miniforge.workflow.governed-host-base-integration-test
  "A governed task's host worktree, cut by the worktree executor over a
   real repository from `:host-base-branch`: at that branch's commit when
   it resolves on the host, and at the repository's HEAD when it does not
   (`governed-environment/acquire!`)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.governed-environment :as governed]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "git ARGS in DIR, its trimmed output."
  [dir & args]
  (str/trim (:out (apply shell/sh "git" "-C" dir args))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repository!
  "A repository under ROOT whose HEAD is one commit past branch `spec`:
   {:repo :spec-sha :head-sha}."
  [root]
  (let [repo (str (fs/path root "repo"))]
    (fs/create-dirs repo)
    (git! repo "init" "-q" "-b" "main")
    (git! repo "config" "user.email" "t@example.invalid")
    (git! repo "config" "user.name" "t")
    (git! repo "config" "commit.gpgsign" "false")
    (spit (str repo "/a.txt") "a\n")
    (git! repo "add" "-A")
    (git! repo "commit" "-q" "-m" "spec")
    (git! repo "branch" "spec")
    (spit (str repo "/b.txt") "b\n")
    (git! repo "add" "-A")
    (git! repo "commit" "-q" "-m" "head")
    {:repo repo :spec-sha (git! repo "rev-parse" "spec") :head-sha (git! repo "rev-parse" "HEAD")}))

(defn- ^{:stratum 1} host-worktree-head
  "The commit the host worktree `governed/acquire!` cuts for a task in
   REPO with HOST-BASE starts at; the capsule is a stand-in."
  [root repo host-base]
  (let [worktrees (dag/create-worktree-executor {:base-path (str (fs/path root "worktrees"))})
        ports     {:create-registry (constantly ::registry)
                   :select-exec     (constantly worktrees)
                   :acquire-env!    (fn [executor task-id env-config]
                                      (if (= worktrees executor)
                                        (dag/acquire-environment! executor task-id env-config)
                                        (dag/ok {:environment-id "cap" :workdir "/workspace"})))
                   :result-ok?      dag/ok?
                   :result-unwrap   dag/unwrap}
        env       (governed/acquire! ::capsule (random-uuid) :governed
                                     {:repo-path repo :branch "task/env-a" :host-base-branch host-base}
                                     ports)]
    (try
      (git! (:worktree-path env) "rev-parse" "HEAD")
      (finally (dag/release-environment! worktrees (:worktree-environment-id env))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-host-worktree-starts-at-its-host-base
  (let [root (str (fs/create-temp-dir {:prefix "mf-host-base-"}))]
    (try
      (let [{:keys [repo spec-sha head-sha]} (repository! root)]
        (testing "given a host base that resolves on the host → the worktree starts at its commit, not the parent's branch"
          (is (= spec-sha (host-worktree-head root repo "spec"))))
        (testing "given a host base that does not resolve on the host → the worktree starts at the repository's HEAD"
          (is (= head-sha (host-worktree-head root repo "absent")))))
      (finally (fs/delete-tree root)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.governed-host-base-integration-test))
