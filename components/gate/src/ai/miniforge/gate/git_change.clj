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
(ns ai.miniforge.gate.git-change
  "What a change does to a file, read from git: the base, diff and
   changed-path helpers the :no-secrets, :syntax and policy-pack gates
   share.

   Every git call is built by `git-argv` (--literal-pathspecs, unquoted
   paths, and for diff --no-textconv --no-ext-diff --text --no-color
   --inter-hunk-context=0) and run by `run`, where a nonzero exit or an
   executor error reads as nil. Git runs where the checkout is: through
   :execution/execute-fn in :execution/capsule-workdir for governed runs,
   else on the host in :execution/worktree-path.

   The base is the first resolvable of the artifact's :code/base-refs and
   the context's :execution/task-base-refs (both the implement phase's
   resume-aware candidates), then the environment's base SHA."
  (:require [ai.miniforge.gate.shell-quote :as shell-quote]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} regular-file-cat
  "A POSIX sh script printing $1 only when it is a regular file, following
   links; anything else exits nonzero unopened. A FIFO blocks its reader
   until a writer comes, and a device such as /dev/zero never ends."
  "test -f \"$1\" && exec cat -- \"$1\"")

(defn ^{:stratum 0} checkout?
  "True when CTX names a checkout to read: an executor (a governed run) or
   a worktree path (a local run)."
  [ctx]
  (boolean (or (get ctx :execution/execute-fn) (get ctx :execution/worktree-path))))

(defn ^{:stratum 0} checkout-path
  "Where CTX's checkout is, as a message names it: the capsule workdir of a
   governed run, else the worktree path."
  [ctx]
  (str (or (get ctx :execution/capsule-workdir) (get ctx :execution/worktree-path))))

(defn ^{:stratum 0} run
  "Run ARGV where CTX's checkout is and return its stdout, or nil when it
   cannot be run or exits outside OK-EXITS (default 0). Through
   :execution/execute-fn in :execution/capsule-workdir (the executor's
   default when absent) for governed runs; otherwise on the host, in
   :execution/worktree-path when present."
  ([ctx argv] (run ctx argv #{0}))
  ([ctx argv ok-exits]
   (let [r (try+
             (if-let [exec! (get ctx :execution/execute-fn)]
               (let [wd    (get ctx :execution/capsule-workdir)
                     r     (exec! (get ctx :execution/executor) (get ctx :execution/environment-id)
                                  (shell-quote/command-line argv) (cond-> {} wd (assoc :workdir wd)))]
                 {:exit (get-in r [:data :exit-code] (if (:ok? r) 0 1))
                  :out  (str (get-in r [:data :stdout] ""))})
               (let [dir (get ctx :execution/worktree-path)]
                 (apply shell/sh (concat argv (when dir [:dir (str dir)])))))
             (catch Exception _ nil))]
     (when (contains? ok-exits (:exit r))
       (str (:out r))))))

(defn ^{:stratum 0} git-argv
  "The argv for `git SUB ARGS` with the safe defaults every call gets."
  [sub & args]
  ;; --no-replace-objects: a push sends the original objects, so the scan
  ;; must not read through a local refs/replace substitute.
  (concat ["git" "--no-replace-objects" "--literal-pathspecs" "-c" "core.quotePath=false" sub]
          (when (= "diff" sub)
            ["--no-textconv" "--no-ext-diff" "--text" "--no-color" "--inter-hunk-context=0"])
          args))

(defn ^{:stratum 0} added-lines
  "[line-number text] for each line a zero-context unified diff adds,
   numbered in the new version."
  [diff]
  (loop [[line & more] (str/split-lines (str diff)) n nil acc []]
    (cond
      (nil? line) acc
      (str/starts-with? line "@@") (recur more (some-> (re-find #"\+(\d+)" line) second parse-long) acc)
      (and n (str/starts-with? line "+")) (recur more (inc n) (conj acc [n (subs line 1)]))
      ;; A context line still occupies a line of the new version.
      (and n (str/starts-with? line " ")) (recur more (inc n) acc)
      :else (recur more n acc))))

(def ^{:stratum 0} ^:private hunk-header
  "A unified diff hunk header: the old-version line the hunk starts at, how
   many lines it removes, the new-version line it starts at and how many
   lines it adds. A count left out is 1."
  #"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")

(defn- ^{:stratum 0} hunk
  "{:old-start :removed :start :added} from the MATCH of a hunk header: the
   old-version line the hunk starts at and how many lines it removes, the
   new-version line it starts at and how many it adds. git numbers a side
   with no lines by the line before it."
  [[_ old-start removed start added]]
  (let [old-start (parse-long old-start)
        removed   (if removed (parse-long removed) 1)
        start     (parse-long start)
        added     (if added (parse-long added) 1)]
    {:old-start old-start
     :removed   removed
     :start     start
     :added     added}))

(defn ^{:stratum 0} removed-lines
  "The old-version lines HUNK (see `hunks`) removes."
  [{:keys [old-start removed]}]
  (range old-start (+ old-start removed)))

(defn ^{:stratum 0} hunk-added-lines
  "The new-version lines HUNK (see `hunks`) adds."
  [{:keys [start added]}]
  (range start (+ start added)))

(defn- ^{:stratum 0} shift
  "How far HUNK moves old-version LINE: the lines it adds less those it
   removes when LINE comes after the hunk, else 0."
  [line {:keys [old-start removed added]}]
  (let [last-line (+ old-start (max 0 (dec removed)))]
    (if (< last-line line) (- added removed) 0)))

(defn- ^{:stratum 0} hunk-cuts
  "The cuts a hunk makes, given the MATCH of its header: none when it adds
   as many lines as it removes. When it only removes, one {:line n
   :base-lines [last next]}: the new-version line after it (git numbers
   such a hunk by the line before it) and the old-version lines either side
   of its end, so a reader can tell a form's own lines from a whole form.
   Else {:line n} for each line it adds."
  [[_ old-start removed start added]]
  (let [removed (if removed (parse-long removed) 1)
        old-end (+ (parse-long old-start) removed)
        start   (parse-long start)
        added   (if added (parse-long added) 1)]
    (cond
      (<= removed added) []
      (zero? added)      [{:line (inc start) :base-lines [(dec old-end) old-end]}]
      :else              (mapv #(hash-map :line %) (range start (+ start added))))))

(defn ^{:stratum 0} scratch-dir
  "A fresh temp directory named from PREFIX that only its owner can enter,
   created with that mode in one step: the base and artifact copies
   written into it can hold the very credentials a gate looks for."
  [prefix]
  (fs/file (fs/create-temp-dir {:prefix prefix
                                :posix-file-permissions "rwx------"})))

(defn ^{:stratum 0} base-candidates
  "Refs to try, in order, for the commit the change is measured from. HEAD
   is not among them: once the implement phase commits, HEAD holds the
   change itself, so a caller that falls back to it says so."
  [artifact ctx]
  (concat (:code/base-refs artifact)
          (:execution/task-base-refs ctx)
          (some-> (get-in ctx [:execution/environment-metadata :base-sha]) vector)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} hunks
  "The hunks of a zero-context unified diff (see `hunk`), in diff order."
  [diff]
  (into []
        (comp (keep (partial re-find hunk-header))
              (map hunk))
        (str/split-lines (str diff))))

(defn ^{:stratum 1} new-line
  "The new-version number of old-version LINE, given HUNKS (see `hunks`),
   none of which removes LINE."
  [hunks line]
  (+ line (transduce (map (partial shift line)) + 0 hunks)))

(defn ^{:stratum 1} cuts
  "Where a zero-context unified diff removes more lines than it writes back
   (see `hunk-cuts`), in diff order."
  [diff]
  (into []
        (comp (keep (partial re-find hunk-header))
              (mapcat hunk-cuts))
        (str/split-lines (str diff))))

(defn ^{:stratum 1} resolve-base
  "The commit the first resolvable candidate names, or nil. A range
   `A...B` (a resumed workspace) resolves to the merge base of A and B."
  [ctx candidates]
  (some (fn [ref]
          (let [[a b] (str/split ref #"\.\.\." 2)]
            (some-> (run ctx (if b
                               (git-argv "merge-base" a b)
                               (git-argv "rev-parse" "--verify" "--quiet" (str ref "^{commit}"))))
                    str/trim
                    not-empty)))
        (filter #(and (string? %) (not (str/blank? %))) candidates)))

(defn ^{:stratum 1} changed-paths
  "The paths CTX's checkout changes against BASE and still holds: tracked
   files whose content differs from BASE's, committed or not, and untracked
   files git does not ignore, each once. Nil when git cannot list either."
  [ctx base]
  (let [tracked   (run ctx (git-argv "diff" "-z" "--name-only" "--no-renames" "--diff-filter=d" base "--"))
        untracked (run ctx (git-argv "ls-files" "-z" "--others" "--exclude-standard"))]
    (when (and tracked untracked)
      (->> (concat (str/split tracked #"\u0000") (str/split untracked #"\u0000"))
           (remove empty?)
           distinct
           vec))))

(defn ^{:stratum 1} file-text
  "PATH's content in CTX's checkout, or nil when PATH is not a regular file
   (following links) or cannot be read."
  [ctx path]
  (run ctx ["sh" "-c" regular-file-cat "sh" path]))

(defn ^{:stratum 1} base-text
  "PATH's content at BASE, or nil when BASE has no blob at PATH or git
   cannot read it."
  [ctx base path]
  (when (and base path)
    (run ctx (git-argv "cat-file" "blob" (str base ":" path)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} base-or-head
  "The commit a gate that reads CTX's checkout measures it from: the first
   resolvable of `base-candidates`, then HEAD, so a run with no resolvable
   base still has its uncommitted and untracked changes read. Nil when not
   even HEAD resolves."
  [artifact ctx]
  (resolve-base ctx (concat (base-candidates artifact ctx) ["HEAD"])))

(defn ^{:stratum 2} version-diff
  "The zero-context diff of TEXT, the artifact's version of PATH, against
   PATH's blob at BASE (against nothing when there is no base blob), or
   nil when git cannot diff them. Both versions are written under DIR as
   NAME and NAME-base and diffed on the host."
  [ctx base path text dir name]
  (let [shown (base-text ctx base path)
        old   (if shown (doto (io/file dir (str name "-base")) (spit shown)) (io/file "/dev/null"))
        new   (doto (io/file dir name) (spit text))]
    (run {} (git-argv "diff" "--no-index" "-U0" "--" (str old) (str new)) #{0 1})))
