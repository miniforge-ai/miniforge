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
(ns ai.miniforge.release-executor.git-process-defaults-integration-test
  "Release's own git calls act on the worktree they run in when
   `babashka.process/*defaults*` binds GIT_DIR, in :extra-env, to another
   repository. A project test: it builds real repositories and pushes,
   which takes longer than a brick test may."
  (:require
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! pushed-repo!]]
   [ai.miniforge.release-executor.git :as git]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-git-calls-ignore-a-git-dir-bound-in-the-process-defaults
  (let [{:keys [base worktree remote]} (pushed-repo! "release-git-defaults-")
        other                          (str (fs/path base "other"))]
    (try
      (git! base "init" "-q" other)
      (git! other "config" "hook.audit.command" "true")
      (let [head (commit-text! worktree "second")
            [logged read hooks pushed]
            (binding [process/*defaults* (assoc process/*defaults* :extra-env {"GIT_DIR" (str (fs/path other ".git"))})]
              [(git/bounded-exec! worktree ["git" "log" "-1" "--format=%s"] 5000)
               (git/exec! worktree ["git" "rev-parse" "HEAD"])
               (git/config-hooks-failure worktree [])
               (git/push-branch! worktree branch)])]
        (testing "given *defaults* binding GIT_DIR, in :extra-env, to a repository whose config defines a hook →
                  a config read, an exec! read, the hook check and a push act on the worktree"
          (is (= "second" (:output logged)))
          (is (= head (:output read)))
          (is (nil? hooks))
          (is (:success? pushed))
          (is (= head (git! remote "rev-parse" branch)))))
      (finally (fs/delete-tree base)))))
