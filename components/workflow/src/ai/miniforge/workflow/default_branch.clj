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
(ns ai.miniforge.workflow.default-branch
  "The branch a run starts from when it names none: the repository's own
   default, not a fixed \"main\". A repository whose default is another
   branch used to work only because a worktree that could not be cut
   from \"main\" fell back to the host's HEAD."
  (:require [ai.miniforge.workflow.boundary.environment :as boundary]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git-line
  "What git prints for ARGS in REPO, trimmed, or nil when it fails or
   prints nothing. It runs without an inherited GIT_DIR or other variable
   that binds git to another repository (`boundary/repository-git`)."
  [repo & args]
  (let [{:keys [exit out]} (apply boundary/repository-git repo args)]
    (when (zero? exit)
      (not-empty (str/trim (str out))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} local-branch? [repo branch]
  (some? (git-line repo "rev-parse" "--verify" "--quiet" (str "refs/heads/" branch))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-default
  "The branch REPO's MODE run starts from when none is named, with its
   source.

   {:branch b :source :origin-head}: the branch `refs/remotes/origin/HEAD`
   names. A local run cuts its worktree from a ref in REPO, so b is the
   local branch of that name, or the remote-tracking ref, such as
   \"origin/develop\", when REPO has no such branch. For a governed run,
   asked only when its capsule cloned nothing, b is the branch name.

   Else {:branch b :source :current-branch}: the branch checked out, or
   \"HEAD\" for a detached checkout, as git names one. nil when REPO is
   not a git repository."
  [repo mode]
  (if-let [remote-head (git-line repo "symbolic-ref" "--quiet" "--short" "refs/remotes/origin/HEAD")]
    (let [branch (str/replace-first remote-head #"^origin/" "")]
      {:branch (if (or (= :governed mode) (local-branch? repo branch)) branch remote-head)
       :source :origin-head})
    (when-let [current (git-line repo "rev-parse" "--abbrev-ref" "HEAD")]
      {:branch current :source :current-branch})))

(comment
  (resolve-default "." :local))
