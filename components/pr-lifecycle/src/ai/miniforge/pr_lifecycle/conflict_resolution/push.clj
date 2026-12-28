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
(ns ai.miniforge.pr-lifecycle.conflict-resolution.push
  "Push the commit that resolves a PR's merge conflicts."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.checked-push :as checked-push]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} push-resolution!
  "Push commit `sha`, the resolution of the PR's conflicts, to the PR
   branch (`checked-push/push!`). It must be the merge of the PR's
   :pr/base-sha into its :pr/head-sha. The gates measure from
   :pr/base-sha, so they read all the PR changes, the resolution
   included, and nothing the merge only brought in. The PR branch must
   still be at :pr/head-sha on origin.
   Returns dag/ok {:pushed? true :pushed-sha :pr-branch}, or the push's
   dag/err."
  [worktree-path {:pr/keys [branch head-sha base-sha]} sha logger]
  (dag/when-let-ok [_ (checked-push/push! {:worktree-path worktree-path
                                           :sha           sha
                                           :parents       [head-sha base-sha]
                                           :base          base-sha
                                           :branch        branch
                                           :expected      head-sha
                                           :logger        logger})]
    (dag/ok {:pushed? true :pushed-sha sha :pr-branch branch})))
