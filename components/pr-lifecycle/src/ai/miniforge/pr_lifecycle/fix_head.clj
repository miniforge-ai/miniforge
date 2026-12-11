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
(ns ai.miniforge.pr-lifecycle.fix-head
  "The commits a fix session must leave where it found them. The fix
   gates read the changes from the commit HEAD named before the session;
   `fix-loop/commit-fix` commits onto HEAD and pushes the PR branch by
   name. A session that commits, or moves the branch, would have that
   push carry commits the gates never read: an agent that commits a
   credential and removes it in a second commit leaves a clean tree and
   the credential in the pushed history. The fix loop reads `state`
   before and after each session and refuses the fix when it changed.
   Git runs in the worktree with the environment the fix loop gives it."
  (:require
   [babashka.process :as process]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git-output
  "Trimmed stdout of `git args` run in `worktree-path` with `git-env` as
   its whole environment, or nil when git fails or cannot start."
  [worktree-path git-env & args]
  (let [{:keys [exit out]} (try+ (apply process/sh {:dir (str worktree-path) :env git-env}
                                        "git" args)
                                 (catch Exception _ nil))]
    (when (= 0 exit)
      (str/trim out))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} state
  "{:head :ref :branch}: the commit HEAD names, the ref HEAD names
   (\"HEAD\" when detached), and the commit `branch`, the ref the fix's
   push sends, names (nil when there is no such branch). All three: the
   fix is committed onto whatever HEAD names, and a session can detach
   HEAD and then move the branch. Nil when git cannot read HEAD."
  [worktree-path git-env branch]
  (when-let [[head ref] (some-> (git-output worktree-path git-env "rev-parse" "HEAD^{commit}"
                                            "--symbolic-full-name" "HEAD")
                                str/split-lines)]
    {:head head
     :ref ref
     :branch (when-not (str/blank? branch)
               (git-output worktree-path git-env "rev-parse" "--verify" "--quiet"
                           (str "refs/heads/" branch "^{commit}")))}))

(defn ^{:stratum 1} new-commits
  "The commits the refs of state `after` reach and those of state
   `before` do not, oldest first; [] when git cannot list them."
  [worktree-path git-env before after]
  (let [tips (fn [s] (remove nil? [(:head s) (:branch s)]))]
    (or (some->> (apply git-output worktree-path git-env "rev-list" "--reverse"
                        (concat (tips after) ["--not"] (tips before)))
                 str/split-lines
                 (remove str/blank?)
                 vec)
        [])))
