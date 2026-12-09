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
   mention a string, the first line of a file that references a token, and
   the source that declares a namespace, at that commit and now. `git` is
   nil when the command fails or git is missing."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.stale-references :as refs]
            [clojure.java.shell :as shell]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} git
  "Stdout of a git command in `dir`, untrimmed, or nil on any failure."
  [dir & args]
  ;; Plain try, class-only catch at an absolute boundary (std 211 ex. a):
  ;; a missing git binary must degrade to the gate's fail-open warning.
  (try
    (let [{:keys [exit out]} (apply shell/sh "git" "-C" (str dir) args)]
      (when (zero? exit) (str out)))
    (catch Exception _ nil)))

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
   opened."
  [worktree path]
  (git-change/file-text {} (str worktree "/" path)))

(defn ^{:stratum 0} change-base
  "The commit the change is measured from: the first resolvable of
   `git-change/base-candidates`, as the :no-secrets and policy-pack gates
   resolve it, else HEAD. It is resolved in the worktree, where every
   other git call here runs."
  [worktree artifact ctx]
  (or (git-change/resolve-base {:execution/worktree-path worktree}
                               (git-change/base-candidates artifact ctx))
      "HEAD"))

(defn ^{:stratum 0} ns-source-paths
  "The non-test paths among SOURCES that Clojure on the JVM loads
   NS-NAME from: its name, dashes as underscores and dots as slashes,
   with .clj or .cljc. Sorted."
  [sources ns-name]
  (let [stem     (-> ns-name (str/replace "-" "_") (str/replace "." "/"))
        suffixes [(str stem ".clj") (str stem ".cljc")]
        loads?   (fn [path] (some #(or (= path %) (str/ends-with? path (str "/" %))) suffixes))]
    (->> sources
         (filter loads?)
         (remove refs/test-path?)
         sort)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} before-content
  "The content of `path` at `base`, or nil when the file is new."
  [worktree base path]
  (git worktree "show" (str base ":" path)))

(defn ^{:stratum 1} worktree-changed-paths
  "Every path the worktree has changed against `base`: committed and
   uncommitted changes and untracked files, whichever attempt made them,
   so a retry that changes nothing is still judged on what an earlier
   attempt left. NUL-delimited and untrimmed, so a name git would quote
   (non-ASCII, a quote, a leading space) is listed as it is on disk."
  [worktree base]
  (let [tracked (str (git worktree "diff" "-z" "--name-only" base "--"))
        untracked (str (git worktree "ls-files" "-z" "--others" "--exclude-standard"))]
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
  [worktree changed-paths needle]
  ;; -e makes the needle an explicit pattern — it can never be parsed
  ;; as an option or pathspec regardless of its first character.
  (when-let [out (git worktree "grep" "-I" "-l" "-z" "-F" "-e" needle "--")]
    (->> (str/split out #"\u0000")
         (remove empty?)
         (remove (set changed-paths))
         vec)))

(defn ^{:stratum 1} first-hit
  "`{:file :line :text}` for the first line of `path` that references
   `token` (`refs/token-referenced?`) -- the evidence an implementer can act
   on without re-running the search. Nil when no line does."
  [worktree token path]
  (when-let [out (git worktree "--literal-pathspecs" "grep" "-n" "-z" "-I" "-F"
                     "-e" token "--" path)]
    (->> (str/split-lines out)
         (remove str/blank?)
         (map #(grep-hit path %))
         (filter #(refs/token-referenced? (:text %) token))
         first)))

(defn ^{:stratum 1} source-paths
  "The paths git tracks in `worktree`, and the change's own PATHS, new
   files included."
  [worktree paths]
  (into (set paths) (remove empty?) (str/split (str (git worktree "ls-files" "-z")) #"\u0000")))

(defn ^{:stratum 1} base-source-paths
  "The paths in `base`'s tree, including those the change has since
   moved: a staged or committed move lists only its destination in
   `worktree-changed-paths`."
  [worktree base]
  (into #{} (remove empty?) (str/split (str (git worktree "ls-tree" "-r" "-z" "--name-only" base)) #"\u0000")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ns-source
  "{:path :before :after} for the worktree source that declares NS-NAME
   (`refs/ns-name-of`), or nil. :after is its content, AFTER-OF's when it
   has the path, else read from the worktree. :before is the namespace's
   content in BASE's tree, wherever it was declared there, nil when
   nowhere: a source moved from .cljc to .clj keeps the content it had.
   SOURCES and BASE-SOURCES are delays of `source-paths` and
   `base-source-paths`."
  [{:keys [worktree base after-of sources base-sources]} ns-name]
  (let [declares? #(= ns-name (refs/ns-name-of %))
        before    (->> (ns-source-paths @base-sources ns-name)
                       (map #(before-content worktree base %))
                       (filter declares?)
                       first)]
    (some (fn [path]
            (let [after (get after-of path (after-content worktree path))]
              (when (declares? after)
                {:path path :before before :after after})))
          (ns-source-paths @sources ns-name))))
