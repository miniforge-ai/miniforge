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
   that name the commit it started from, and the change's diff against that
   commit."
  (:require
   [clojure.java.shell :as shell]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private modified-files-diff-args
  "git arguments, ahead of the base ref, for the diff the reviewer sees.
   Paths match literally, so a name such as `[id].clj` is not read as a
   glob. Color and external diff drivers are off, so the output is plain
   unified diff. `--diff-filter=M` keeps only files the base already had:
   a file the change created or deleted is all the change's, and the
   artifact already shows a created one whole."
  ["--literal-pathspecs" "diff" "--no-color" "--no-ext-diff" "--diff-filter=M"])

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

(defn- ^{:stratum 1} diff-against
  "\"\" when no path changed, nil when git cannot diff against REF. A REF
   starting with \"-\" would be read as an option, so it is never run."
  [worktree-path paths ref]
  (when-not (str/starts-with? (str ref) "-")
    (let [{:keys [exit out]} (apply shell/sh "git" "-C" worktree-path
                                    (concat modified-files-diff-args [ref "--"] paths))]
      (when (zero? exit) out))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} base-diff
  "The worktree's diff of PATHS against the first base ref git can use,
   for files that ref already had. Nil when there is no worktree, no ref
   works, or no such file changed."
  [ctx paths]
  (when-let [dir (and (seq paths) (worktree-path ctx))]
    (some-> (some (partial diff-against dir paths) (base-refs ctx))
            str/trim-newline
            not-empty)))
