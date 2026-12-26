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
(ns ai.miniforge.dag-executor.worktree-locked-entry-test
  "A task's worktree entry left locked with its directory gone, as when a
   `git worktree add` killed at the deadline dies before git cleans up:
   the next `create-worktree` for the task unlocks and prunes the entry and
   makes the worktree on its branch. Here, not in the dag-executor
   component, because it runs real git and takes over 100 ms."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.worktree.provision :as provision]
   [ai.miniforge.git-repo-fixtures :as fixtures :refer [git!]]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-locked-entry-of-a-killed-add-is-recovered-test
  (testing "a locked entry whose directory is gone no longer blocks the
            task's next worktree"
    (fs/with-temp-dir [root {}]
      (let [repo   (fixtures/repo! (fs/path root "repo") {"a.txt" "a"})
            base   (str (fs/path root "worktrees"))
            path   (str (fs/path base "task-demo"))
            branch (git! repo "rev-parse" "--abbrev-ref" "HEAD")]
        (git! repo "worktree" "add" "-q" "-b" "task-demo" path branch)
        (git! repo "worktree" "lock" path)
        (fs/delete-tree path)
        (let [r (provision/create-worktree base repo "task-demo" branch nil)]
          (is (:ok? r) (pr-str (:error r)))
          (is (= "task-demo" (git! path "rev-parse" "--abbrev-ref" "HEAD"))
              "made on the -b path, not the detached fallback")
          (is (not-any? #(fs/exists? (fs/path % "locked"))
                        (fs/list-dir (fs/path repo ".git" "worktrees")))))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.worktree-locked-entry-test))
