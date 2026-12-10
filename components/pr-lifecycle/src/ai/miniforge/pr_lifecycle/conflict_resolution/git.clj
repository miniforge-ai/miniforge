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
(ns ai.miniforge.pr-lifecycle.conflict-resolution.git
  "Git plumbing for the spec §6.4 PR conflict hook: list the paths the
   attempted merge left unmerged, and push the resolution commit to the PR
   branch."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [babashka.process :as process]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-cmd
  [cwd args]
  (try
    (let [r (apply process/shell
                   {:dir cwd :out :string :err :string :continue true}
                   args)]
      (if (zero? (:exit r))
        (dag/ok {:output (:out r "")})
        (dag/err :command-failed (str/trim (:err r ""))
                 {:exit-code (:exit r) :args args})))
    (catch Exception e
      (dag/err :command-exception (.getMessage e) {:args args}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} extract-conflict-paths
  "Run `git diff --name-only --diff-filter=U -z` in `worktree-path` to
   list paths the index has marked unmerged. Returns a vector of
   relative path strings (possibly empty), or a dag/err if git
   itself failed. Paths are verbatim: without `-z`, git C-quotes names
   with non-ASCII bytes, double quotes, backslashes or control
   characters. Only the empty strings between NULs are dropped, so a
   name keeps any leading or surrounding whitespace.

   Spec §6.1 conflict-input requires this list — the resolution
   agent reads each path's content (via build-resolution-task in
   workflow.merge-resolution.prompt) so the LLM can see what to fix."
  [worktree-path]
  (let [r (run-cmd worktree-path
                   ["git" "diff" "--name-only" "--diff-filter=U" "-z"])]
    (if (dag/ok? r)
      (let [out (:output (:data r))]
        (dag/ok (->> (str/split out #"\u0000")
                     (remove empty?)
                     vec)))
      r)))

(defn ^{:stratum 1} rev-parse
  "Resolve a ref to a full SHA in `worktree-path`. Wraps `git
   rev-parse <ref>` and returns the trimmed SHA via dag/ok or a
   dag/err on failure."
  [worktree-path ref]
  (let [r (run-cmd worktree-path ["git" "rev-parse" ref])]
    (if (dag/ok? r)
      (dag/ok {:sha (str/trim (:output (:data r)))})
      r)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push-resolution!
  "Push the worktree's current HEAD to origin/<pr-branch> via plain
   `git push`. The resolution commit is a merge commit on top of
   the PR branch's existing HEAD (parents = [PR-HEAD base-HEAD]),
   so the push is a fast-forward update of the PR branch — no
   force-push needed.

   Plain push rejects non-fast-forwards by default, which is the
   right safety: if upstream moved out from under us between merge
   attempt and push, the conflict-input we resolved against is
   stale and we'd want to re-evaluate rather than overwrite the
   new state.

   Returns dag/ok `{:pushed-sha <sha>}` on success, or the dag/err
   from the underlying git push on failure."
  [worktree-path pr-branch]
  (let [push-r (run-cmd worktree-path
                        ["git" "push" "origin"
                         (str "HEAD:" pr-branch)])]
    (if (dag/ok? push-r)
      (let [sha-r (rev-parse worktree-path "HEAD")]
        (if (dag/ok? sha-r)
          (dag/ok {:pushed?    true
                   :pushed-sha (:sha (:data sha-r))
                   :pr-branch  pr-branch})
          sha-r))
      push-r)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Unmerged paths in a worktree mid-merge
  (extract-conflict-paths "/path/to/worktree")
  ;; => (dag/ok ["src/conflict.txt"])

  :leave-this-here)
