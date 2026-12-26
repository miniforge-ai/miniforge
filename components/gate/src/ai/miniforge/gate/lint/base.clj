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
  "Whether a failing linter printed anything the task's base commit does
   not: the linter runs again over the base's copy of its files, in an
   export of the base tree. Findings compare without line and column,
   which an edit above them moves, and one the base reports N times
   excuses at most N. Every other line must be one the base run printed
   too, numbers aside, so a tool failure the base lacks still denies."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.resource-cleanup.interface :as resource-cleanup]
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
  "RUN's stdout then stderr as lines, blank ones left out."
  [run]
  (remove str/blank? (str/split-lines (str (get run :out) "\n" (get run :err)))))

(defn- ^{:stratum 0} finished?
  "True when RUN ended on its own: it exited with a code below 128. A
   process a signal ended, such as an out-of-memory kill, exits 128 plus
   the signal, after printing only part of what it would have."
  [run]
  (and (= :exited (get run :outcome)) (< (get run :exit) 128)))

(defn- ^{:stratum 0} base-has?
  "True when BASE holds PATH as a regular file, nil when git cannot list
   it. A symlink there is not the file the change wrote, and a linter
   would read its target instead."
  [ctx base path]
  (some-> (git-change/run ctx (git-change/git-argv "ls-tree" base "--" path))
          (str/starts-with? "100")))

(defn- ^{:stratum 0} tree-ctx
  "CTX with the base TREE as the checkout a linter runs in."
  [ctx tree]
  (assoc ctx :execution/worktree-path tree :execution/capsule-workdir tree))

(defn ^{:stratum 0} split-by-base
  "LINES as {:kept [..] :excused [..]}, in order. A line is excused while
   BASE-COUNTS ({key n}) has some of its KEY-OF key left; every other line
   is kept."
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
        output  (finding/cut finding/max-output-chars (str/join "\n" lines))
        message (messages/t :lint/base-findings {:linter (name id) :output output})]
    {:type    :lint-base-findings
     :linter  id
     :files   files
     :message message}))

(defn- ^{:stratum 0} base-noted
  "ERROR with the base's own finding LINES after its output, cut to what
   the per-denial limit leaves after ERROR's message."
  [error lines]
  (let [room   (max 0 (- finding/max-output-chars (count (get error :message))))
        output (finding/cut room (str/join "\n" lines))]
    (update error :message str "\n\n" (messages/t :lint/base-had {:output output}))))

(defn- ^{:stratum 0} new-file-split
  "KEPT as [sure other]: SURE the findings (KEY-OF gives them a [path
   message] key) on one of PATHS, files the base listing showed the base
   lacks, which no base run could excuse; OTHER every other line."
  [key-of paths kept]
  (let [sure? #(let [k (key-of %)] (and (vector? k) (contains? paths (first k))))]
    [(filterv sure? kept) (filterv (complement sure?) kept)]))

(defn ^{:stratum 0} base-finding?
  "True when ENTRY is the warning for findings the base already reports."
  [entry]
  (= :lint-base-findings (get entry :type)))

(defn ^{:stratum 0} remove!
  "Delete the export `export!` returned, where CTX's checkout is, with a
   pending interrupt held off so that the delete still runs after one. A
   cleanup (`git-change/cleanup!`): a delete that fails or does not finish
   is logged and never changes the gate's verdict."
  [ctx {:keys [dir]}]
  (when dir
    (resource-cleanup/holding-interrupt (partial git-change/cleanup! ctx ["rm" "-rf" "--" dir]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} line-key
  "LINE as the head and base runs compare it: [path message] when it is a
   finding on one of the PRINTED paths, else the line with each run of
   digits as N, so a summary's timing and counts do not tell runs apart."
  [printed line]
  (let [[_ path message] (re-matches finding-line line)]
    (if (contains? printed path)
      [path message]
      (str/replace line #"\d+" "N"))))

(defn ^{:stratum 1} export!
  "BASE's tree, written where CTX's checkout is, as {:dir d :tree t}: T
   holds the files and D, its parent, is what `remove!` deletes. Nil when
   the export fails."
  [ctx base]
  (when-let [dir (some-> (git-change/run ctx ["sh" "-c" export-script "sh" base]) str/trim not-empty)]
    (when (str/starts-with? dir "/")
      {:dir dir :tree (str dir "/tree")})))

(defn- ^{:stratum 1} base-output
  "The lines LINTER prints over BASE-FILES in the base tree that EXPORT
   (a delay) holds, or nil when there is none or that run did not end on
   its own."
  [ctx export linter base-files]
  (when-let [tree (and (seq base-files) (get @export :tree))]
    (let [run (command/run-linter (tree-ctx ctx tree) linter base-files)]
      (when (finished? run)
        (vec (output-lines run))))))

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
  "The gate entries for LINTER's failed RUN over FILES, given EXPORT, a
   delay of the base tree (`with-base-tree`). The linter runs again over
   the FILES that BASE holds as regular files. A warning when that run
   reports each of RUN's findings at least as often and printed each of
   its other lines; else an error showing what the base lacks, then the
   base's own findings. A run that did not end on its own keeps every
   line. When the export or a `base-has?` read it needed returned nil, so
   the base was not compared, the error is marked :check/from-failed-read,
   but for the findings on files the base listing showed it lacks: no base
   run could excuse those, so they are an error of their own, unmarked."
  [ctx base export linter files run]
  (let [head-key   (partial line-key (printed-paths files))
        lines      (output-lines run)
        findings?  (and (finished? run) (some (comp vector? head-key) lines))
        has        (when findings? (mapv (partial base-has? ctx base) files))
        base-files (filterv some? (map #(when %2 %1) files has))
        new-files  (filterv some? (map #(when (false? %2) %1) files has))
        base-key   (partial line-key (printed-paths base-files))
        base-lines (base-output ctx export linter base-files)
        base-found (filterv (comp vector? base-key) base-lines)
        printed?   (set (remove vector? (map base-key base-lines)))
        {:keys [kept excused]} (split-by-base head-key (frequencies (map base-key base-found)) lines)
        failed?    (or (some nil? has) (and (seq base-files) (nil? (get @export :tree))))
        [sure other] (if failed? (new-file-split head-key (printed-paths new-files) kept) [[] kept])
        error      #(cond-> (finding/run-error linter files (kept-run run %)) (seq base-found) (base-noted base-found))]
    (cond
      (and (seq excused) (every? (comp printed? head-key) kept))
      [(base-warning linter files excused)]

      (empty? sure)
      [(cond-> (if (seq base-found) (error kept) (finding/run-error linter files run))
         failed? (assoc :check/from-failed-read true))]

      :else
      (cond-> [(finding/run-error linter new-files (kept-run run sure))]
        (seq other) (conj (assoc (error other) :check/from-failed-read true))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (split-by-base (partial line-key #{"src/a.clj"})
                 {["src/a.clj" "SL003 file uses 4 distinct layers (max 3)"] 1}
                 ["src/a.clj:40:1: SL003 file uses 4 distinct layers (max 3)"])
  :leave-this-here)
