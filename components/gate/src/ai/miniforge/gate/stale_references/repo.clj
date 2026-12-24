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
(ns ai.miniforge.gate.stale-references.repo
  "What the :stale-references gate reads from the task's worktree: the
   commit the change is measured from, the paths changed against it, a
   path's content at that commit and in the worktree, the files that
   mention a string, and the first line of a file that references a token.
   `git` is nil when the command fails or git is missing. Each takes the
   `checkout` map: a governed run's git runs in the capsule's checkout,
   which the agent edited, not the host worktree, which holds the base."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.stale-references :as refs]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} checkout
  "Where CTX's checkout is, as `git-change/run` reads it: through
   :execution/execute-fn in :execution/capsule-workdir for a governed run,
   else in :execution/worktree-path on the host. Without :execution/git-env,
   so a host git inherits this process's environment, as `git -C` did."
  [ctx]
  (select-keys ctx [:execution/worktree-path :execution/execute-fn :execution/executor
                    :execution/environment-id :execution/capsule-workdir]))

(defn ^{:stratum 0} git
  "Stdout of a git command in `checkout`, untrimmed, or nil when it exits
   nonzero or cannot start (`git-change/run`): a missing git binary
   degrades to the gate's fail-open warning."
  [checkout & args]
  (git-change/run checkout (into ["git"] args)))

(defn- ^{:stratum 0} grep-hit
  [path line]
  ;; git grep -n -z prints path NUL lineno NUL text.
  (let [[_ lineno text] (str/split line #"\u0000" 3)]
    {:file path
     :line (some-> lineno str/trim parse-long)
     :text (str/trim (str text))}))

(defn ^{:stratum 0} after-content
  "The content of `path` in `checkout`, or nil when it is not a regular
   file (following links) or cannot be read: a FIFO or a device is never
   opened. A governed run reads the capsule's checkout, confined to it
   (`git-change/capsule-file-text`): an absolute path, `..`, or a link out
   of the checkout reads nothing. Otherwise `path`, an absolute one too, is
   read under the host worktree, a relative one resolved from the process
   directory as `git` resolves it."
  [checkout path]
  (if (get checkout :execution/execute-fn)
    (git-change/capsule-file-text checkout path)
    (git-change/file-text {} (str (get checkout :execution/worktree-path) "/" path))))

(defn ^{:stratum 0} change-base
  "The commit the change is measured from: the first resolvable of
   `git-change/base-candidates`, as the :no-secrets and policy-pack gates
   resolve it, else HEAD. It is resolved in the checkout, where every
   other git call here runs."
  [checkout artifact ctx]
  (or (git-change/resolve-base checkout (git-change/base-candidates artifact ctx))
      "HEAD"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} before-content
  "The content of `path` at `base`, or nil when the file is new."
  [checkout base path]
  (git checkout "show" (str base ":" path)))

(defn ^{:stratum 1} worktree-changed-paths
  "Every path the worktree has changed against `base`: committed and
   uncommitted changes and untracked files, whichever attempt made them,
   so a retry that changes nothing is still judged on what an earlier
   attempt left. NUL-delimited and untrimmed, so a name git would quote
   (non-ASCII, a quote, a leading space) is listed as it is on disk."
  [checkout base]
  (let [tracked (str (git checkout "diff" "-z" "--name-only" base "--"))
        untracked (str (git checkout "ls-files" "-z" "--others" "--exclude-standard"))]
    (->> (concat (str/split tracked #"\u0000") (str/split untracked #"\u0000"))
         (remove empty?)
         distinct
         vec)))

(defn ^{:stratum 1} referencing-files
  "Repo files outside `changed-paths` mentioning `needle`, named as on
   disk (NUL-delimited, as `worktree-changed-paths` lists them). Always a
   whole-repo `git grep` -- cheap, and the argv stays constant-size;
   scoping to importers is a set intersection in the caller, never a
   pathspec list that could outgrow the OS argument limit."
  [checkout changed-paths needle]
  ;; -e makes the needle an explicit pattern — it can never be parsed
  ;; as an option or pathspec regardless of its first character.
  (when-let [out (git checkout "grep" "-I" "-l" "-z" "-F" "-e" needle "--")]
    (->> (str/split out #"\u0000")
         (remove empty?)
         (remove (set changed-paths))
         vec)))

(defn ^{:stratum 1} first-hit
  "`{:file :line :text}` for the first line of `path` that references
   `token` (`refs/token-referenced?`) -- the evidence an implementer can act
   on without re-running the search. Nil when no line does."
  [checkout token path]
  (when-let [out (git checkout "--literal-pathspecs" "grep" "-n" "-z" "-I" "-F"
                     "-e" token "--" path)]
    (->> (str/split-lines out)
         (remove str/blank?)
         (map #(grep-hit path %))
         (filter #(refs/token-referenced? (:text %) token))
         first)))
