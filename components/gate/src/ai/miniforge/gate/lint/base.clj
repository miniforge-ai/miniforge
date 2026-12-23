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
(ns ai.miniforge.gate.lint.base
  "Which of a failing linter's findings the task's base commit already
   has: the linter runs again over the base's copy of its files, in an
   export of the base tree. Findings compare without line and column,
   which an edit above them moves, and one the base reports N times
   excuses at most N."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.shell-quote :as shell-quote]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private finding-line
  "A finding as linters print it, `path:line:message` or
   `path:line:column:message`, capturing the path and the message."
  #"(.+?):\d+(?::\d+)?:\s*(.*)")

(def ^{:stratum 0} ^:private export-script
  "POSIX sh: write commit $1's tree into tree/ under a new private temp
   directory, through an index of its own so the checkout's is never
   touched, and print the directory. On any failure it removes the
   directory and exits 1."
  (str "d=$(mktemp -d) || exit 1\n"
       "if GIT_INDEX_FILE=\"$d/index\" " (shell-quote/command-line (git-change/git-argv "read-tree")) " \"$1\""
       " && GIT_INDEX_FILE=\"$d/index\" " (shell-quote/command-line (git-change/git-argv "checkout-index" "-a"))
       " --prefix=\"$d/tree/\"; then printf '%s' \"$d\"; else rm -rf -- \"$d\"; exit 1; fi"))

(defn- ^{:stratum 0} printed-paths
  "FILES as a linter may print them: as given, or with the `./` that
   keeps a leading `-` from reading as an option."
  [files]
  (into (set files) (map #(str "./" %)) files))

(defn- ^{:stratum 0} output-lines
  [run]
  (str/split-lines (str (get run :out) "\n" (get run :err))))

(defn- ^{:stratum 0} base-has?
  "True when BASE holds PATH as a regular file. A symlink there is not the
   file the change wrote, and a linter would read its target instead."
  [ctx base path]
  (boolean (some-> (git-change/run ctx (git-change/git-argv "ls-tree" base "--" path))
                   (str/starts-with? "100"))))

(defn- ^{:stratum 0} tree-ctx
  "CTX with the base TREE as the checkout a linter runs in."
  [ctx tree]
  (assoc ctx :execution/worktree-path tree :execution/capsule-workdir tree))

(defn ^{:stratum 0} split-by-base
  "LINES as {:kept [..] :excused [..]}, in order. A line KEY-OF reads as a
   finding is excused while BASE-COUNTS ({key n}) has some of its key
   left; every other line is kept."
  [key-of base-counts lines]
  (dissoc (reduce (fn [acc line]
                    (let [k (key-of line)]
                      (if (pos? (get-in acc [:left k] 0))
                        (-> acc (update :excused conj line) (update-in [:left k] dec))
                        (update acc :kept conj line))))
                  {:left base-counts :kept [] :excused []}
                  lines)
          :left))

(defn- ^{:stratum 0} kept-run
  "RUN with only the KEPT lines as its output."
  [run kept]
  (assoc run :out (str/join "\n" kept) :err ""))

(defn- ^{:stratum 0} base-warning
  [linter files lines]
  (let [id      (get linter :id)
        output  (str/join "\n" lines)
        message (messages/t :lint/base-findings {:linter (name id) :output output})]
    {:type    :lint-base-findings
     :linter  id
     :files   files
     :message message}))

(defn- ^{:stratum 0} base-noted
  "ERROR with the base's own finding LINES after its output."
  [error lines]
  (let [output (str/join "\n" lines)]
    (update error :message str "\n\n" (messages/t :lint/base-had {:output output}))))

(defn ^{:stratum 0} base-finding?
  "True when ENTRY is the warning for findings the base already reports."
  [entry]
  (= :lint-base-findings (get entry :type)))

(defn ^{:stratum 0} remove!
  "Delete the export `export!` returned, where CTX's checkout is."
  [ctx {:keys [dir]}]
  (when dir
    (git-change/run ctx ["rm" "-rf" "--" dir])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finding-like?
  "True when LINE reads as a finding on any path."
  [line]
  (some? (re-matches finding-line line)))

(defn ^{:stratum 1} finding-key
  "LINE as [path message] when it is a finding on one of the PRINTED
   paths, else nil."
  [printed line]
  (when-let [[_ path message] (re-matches finding-line line)]
    (when (contains? printed path)
      [path message])))

(defn ^{:stratum 1} export!
  "BASE's tree, written where CTX's checkout is, as {:dir d :tree t}: T
   holds the files and D, its parent, is what `remove!` deletes. Nil when
   the export fails."
  [ctx base]
  (when-let [dir (some-> (git-change/run ctx ["sh" "-c" export-script "sh" base]) str/trim not-empty)]
    (when (str/starts-with? dir "/")
      {:dir dir :tree (str dir "/tree")})))

(defn- ^{:stratum 1} base-findings
  "The finding lines (by KEY-OF) LINTER reports over BASE-FILES in the
   base tree that EXPORT (a delay) holds, or nil when there is none or
   that run did not end on its own."
  [ctx export linter key-of base-files]
  (when-let [tree (and (seq base-files) (get @export :tree))]
    (let [run (command/run-linter (tree-ctx ctx tree) linter base-files)]
      (when (= :exited (get run :outcome))
        (filterv key-of (output-lines run))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-base-tree
  "F called with a delay of BASE's tree exported where CTX's checkout is
   (`export!`'s value). The export runs only if F derefs the delay, and is
   removed when F returns, so F must be done with it by then."
  [ctx base f]
  (let [export (delay (export! ctx base))]
    (try
      (f export)
      (finally
        (when (realized? export)
          (remove! ctx @export))))))

(defn ^{:stratum 2} outcome
  "The gate entry for LINTER's failed RUN over FILES, given EXPORT, a
   delay of the base tree (`with-base-tree`). A warning when the base
   reports every finding, at least as often, over the files BASE has,
   and no other line reads as a finding; else an error showing the
   findings the base lacks, then the base's own. A run that did not end
   on its own keeps every finding."
  [ctx base export linter files run]
  (let [key-of     (partial finding-key (printed-paths files))
        lines      (output-lines run)
        head-keys  (when (= :exited (get run :outcome)) (keep key-of lines))
        base-files (when (seq head-keys) (filterv (partial base-has? ctx base) files))
        base-lines (base-findings ctx export linter key-of base-files)
        {:keys [kept excused]} (split-by-base key-of (frequencies (map key-of base-lines)) lines)]
    (cond
      (and (seq excused) (not-any? finding-like? kept)) (base-warning linter files excused)
      (seq base-lines) (base-noted (finding/run-error linter files (kept-run run kept)) base-lines)
      :else (finding/run-error linter files run))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (split-by-base (partial finding-key #{"src/a.clj"})
                 {["src/a.clj" "SL003 file uses 4 distinct layers (max 3)"] 1}
                 ["src/a.clj:40:1: SL003 file uses 4 distinct layers (max 3)"])
  :leave-this-here)
