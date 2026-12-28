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
(ns ai.miniforge.phase-software-factory.task-base
  "What a task's change is measured against: the task's worktree, the refs
   that name the commit it started from, and the change's diff against the
   base every gate measures from."
  (:require
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.phase.interface.task-base :as recorded]
   [ai.miniforge.release-executor.interface :as release-executor]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} worktree-path
  [ctx]
  (or (get ctx :execution/worktree-path)
      (get ctx :worktree-path)))

(defn ^{:stratum 0} base-refs
  "CTX's refs for the task's base, most exact first: the commit the task
   started from, then its base branch on origin, then locally."
  [ctx]
  (let [base-sha    (get-in ctx [:execution/environment-metadata :base-sha])
        base-branch (or (get-in ctx [:execution/environment-metadata :base-branch])
                        (get-in ctx [:execution/opts :branch])
                        (get-in ctx [:execution/input :branch]))]
    (cond-> []
      base-sha    (conj base-sha)
      base-branch (conj (str "origin/" base-branch) base-branch))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} base-diff
  "ARTIFACT's change to PATHS, as `gate/change-diff` reads it: from the
   base the gates measure from, the refs the implement phase recorded
   before a resumed run's restored checkpoint, and in the capsule for a
   governed run. A host git runs without the repository variables a git
   hook exports, which would point it at another repository."
  [artifact ctx paths]
  (let [dir  (worktree-path ctx)
        refs (recorded/recorded-refs ctx)
        env  (or (get ctx :execution/git-env) (release-executor/local-git-env))]
    (gate/change-diff artifact
                      (assoc ctx
                             :execution/worktree-path dir
                             :execution/task-base-refs refs
                             :execution/git-env env)
                      paths)))
