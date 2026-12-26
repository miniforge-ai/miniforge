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
(ns ai.miniforge.pr-lifecycle.fix-commit
  "Commit the files an agent wrote, and only those, with no hook run."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} commit!
  "Stage `files` (an applied artifact's `:code/files`) and commit them on
   HEAD's commit with `message`, every git command with hooks disabled: the files
   are an agent's, and a hook they changed must not run. Nothing is staged
   when the config now defines one: `files` may hold a file it includes.

   Only `files` are staged, never the whole tree: the worktree can hold
   changes the agent's artifact did not make. They are staged and
   committed under git's own index lock (`fix-stage`): the lock file
   replaces the index only after the commit succeeds, so a staging or
   commit failure leaves the index as it was, a retry never commits
   leftovers, and a concurrent git command is never overwritten. The
   commit is built from the lock file on the commit HEAD named when
   staging filled it (`fix-stage/commit-tree!`), and `branch`, or with nil
   HEAD, moves to it only while it still names that commit
   (`fix-stage/move-head!`), so the id returned is the commit this built,
   whatever moved HEAD meanwhile.

   Returns dag/ok {:commit-sha :parent}, or dag/err :stage-failed,
   :commit-failed or :index-update-failed."
  [worktree-path branch message files]
  ;; Each step runs only when the ones before it passed.
  (let [{hook :error} (fix-stage/check-hooks worktree-path)
        staged        (if hook {:error (:message hook)} (fix-stage/stage-files! worktree-path files))
        env           (System/getenv)
        built         (when-not (:error staged)
                        (fix-stage/commit-tree! worktree-path env staged message))
        committed     (dag/when-let-ok [{commit :data} built]
                        (fix-stage/move-head! worktree-path env branch commit))
        install-error (when (dag/ok? committed)
                        (fix-stage/install-index! staged))]
    (cond
      (:error staged)           (dag/err :stage-failed (:error staged))
      (not (dag/ok? committed)) (fix-stage/abandon-index! staged committed)
      install-error             (dag/err :index-update-failed install-error)
      :else                     committed)))

;------------------------------------------------------------------------------ Rich Comment
(comment (commit! "/path/to/worktree" nil "fix: a typo" [{:path "a.txt" :action :modify}]))
