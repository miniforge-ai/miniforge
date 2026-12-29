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
   `git` is nil when the command fails, git is missing, or it does not
   finish (it runs under `git-change/run`). Each read takes the gate's
   CTX, so one that gives no answer counts against the check."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.stale-references :as refs]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git
  "Stdout of a git command in `dir`, untrimmed, or nil when it exits
   outside `answers`, the exits its caller reads as answers, or gives no
   answer otherwise. It runs by `git-change/answer-argv`, so git's exit 1
   is 3, in this process's directory under `git-change/run`'s deadline
   and interrupt handling, watched by CTX (`git-change/watch-only`)."
  [ctx dir answers & args]
  (git-change/run (git-change/watch-only ctx) (git-change/answer-argv (into ["git" "-C" (str dir)] args)) answers))

(defn- ^{:stratum 0} grep-hit
  [path line]
  ;; git grep -n -z prints path NUL lineno NUL text.
  (let [[_ lineno text] (str/split line #"\u0000" 3)]
    {:file path
     :line (some-> lineno str/trim parse-long)
     :text (str/trim (str text))}))

(defn ^{:stratum 0} after-content
  "The content of `worktree`/`path`, a relative `worktree` resolved from
   the process directory as `git` resolves it (an absolute `path` too is
   read under the worktree), or nil when it is not a regular file
   (following links) or cannot be read: a FIFO or a device is never
   opened. A path that cannot be shown to be a regular file or not, and a
   read that fails, are noted (`git-change/file-text`)."
  [ctx worktree path]
  (git-change/file-text (git-change/watch-only ctx) (str worktree "/" path)))

(defn ^{:stratum 0} change-base
  "The commit the change is measured from: the first resolvable of
   `git-change/base-candidates`, as the :no-secrets and policy-pack gates
   resolve it, else HEAD. It is resolved in the worktree, where every
   other git call here runs."
  [worktree artifact ctx]
  (or (git-change/resolve-base (assoc (git-change/watch-only ctx) :execution/worktree-path worktree)
                               (git-change/base-candidates artifact ctx))
      "HEAD"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} before-content
  "The content of `path` at `base`, or nil when `base` holds no file
   there: `git ls-tree` lists it first, so a new file is an answer, not a
   failed read. Nil, with no git run, for a path that is not
   `git-change/relative-path?`; a line break in the name is read, since
   the listing is NUL-delimited. Git prints the name with empty
   and `.` segments dropped, which is how `./src/a.clj` and `src//a.clj`
   name src/a.clj: the blob counts only when its printed name is `path`
   so spelled, which src's children, listed for `src/`, are not. Its
   content is read by the printed name."
  [ctx worktree base path]
  (when (git-change/relative-path? path)
    (let [spelled (str/join "/" (remove #{"" "."} (str/split path #"/")))]
      (when-let [file (some (fn [entry]
                              (let [[meta file] (str/split entry #"\t" 2)]
                                (when (and (= spelled file) (= "blob" (second (str/split meta #" ")))) file)))
                            (some-> (git ctx worktree #{0} "--literal-pathspecs" "ls-tree" "-z" base "--" path)
                                    (str/split #"\u0000")))]
        (git ctx worktree #{0} "show" (str base ":" file))))))

(defn ^{:stratum 1} worktree-changed-paths
  "Every path the worktree has changed against `base`: committed and
   uncommitted changes and untracked files, whichever attempt made them,
   so a retry that changes nothing is still judged on what an earlier
   attempt left. NUL-delimited and untrimmed, so a name git would quote
   (non-ASCII, a quote, a leading space) is listed as it is on disk."
  [ctx worktree base]
  (let [tracked (str (git ctx worktree #{0} "diff" "-z" "--name-only" base "--"))
        untracked (str (git ctx worktree #{0} "ls-files" "-z" "--others" "--exclude-standard"))]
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
  [ctx worktree changed-paths needle]
  ;; -e makes the needle an explicit pattern — it can never be parsed
  ;; as an option or pathspec regardless of its first character.
  (when-let [out (git ctx worktree git-change/answer-exits "grep" "-I" "-l" "-z" "-F" "-e" needle "--")]
    (->> (str/split out #"\u0000")
         (remove empty?)
         (remove (set changed-paths))
         vec)))

(defn ^{:stratum 1} first-hit
  "`{:file :line :text}` for the first line of `path` that references
   `token` (`refs/token-referenced?`) -- the evidence an implementer can act
   on without re-running the search. Nil when no line does."
  [ctx worktree token path]
  (when-let [out (git ctx worktree git-change/answer-exits "--literal-pathspecs" "grep" "-n" "-z" "-I" "-F"
                      "-e" token "--" path)]
    (->> (str/split-lines out)
         (remove str/blank?)
         (map #(grep-hit path %))
         (filter #(refs/token-referenced? (:text %) token))
         first)))
