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
   too, numbers aside, so a tool failure the base lacks still denies.
   A failed run that names none of its files is compared too: when the
   base run fails, names none of them and prints each of its lines, the
   linter cannot run here, and the denial is unfinished. Those lines are
   compared without each run's own directory (`finding/failure-key`).
   A linter declared `:scope :repository` checks the whole repository, so
   its report names no changed file: the base run must fail too, and print
   every line the change's run does, as often and unchanged. Such a linter
   prints only what fails, without source positions or timings."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.resource-cleanup.interface :as resource-cleanup]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private export-script
  "POSIX sh: write commit $1's tree into tree/ under a new private temp
   directory, through an index of its own so the checkout's is never
   touched, and print the directory. On any failure it removes the
   directory and exits 1."
  (str "d=$(mktemp -d) || exit 1\n"
       "if GIT_INDEX_FILE=\"$d/index\" " (shell-quote/command-line (git-change/git-argv "read-tree")) " \"$1\""
       " && GIT_INDEX_FILE=\"$d/index\" " (shell-quote/command-line (git-change/git-argv "checkout-index" "-a"))
       " --prefix=\"$d/tree/\"; then printf '%s' \"$d\"; else rm -rf -- \"$d\"; exit 1; fi"))

(defn ^{:stratum 0} line-key
  "LINE as the head and base runs compare it: [path message] when it is a
   finding on one of the PRINTED paths, else the line with each run of
   digits as N, so a summary's timing and counts do not tell runs apart."
  [printed line]
  (or (finding/positioned-key printed line)
      (str/replace line #"\d+" "N")))

(defn- ^{:stratum 0} printed-paths
  "FILES as a linter may print them: as given, or with the `./` that
   keeps a leading `-` from reading as an option."
  [files]
  (into (set files) (map #(str "./" %)) files))

(defn- ^{:stratum 0} output-lines
  "RUN's stdout then stderr as lines, blank ones left out."
  [run]
  (remove str/blank? (str/split-lines (str (get run :out) "\n" (get run :err)))))

(defn- ^{:stratum 0} names-file?
  "True when LINES hold one of FILES anywhere, in either form
   `printed-paths` returns: `./path` holds `path`."
  [files lines]
  (some (partial str/includes? (str/join "\n" lines)) files))

(defn- ^{:stratum 0} finished?
  "True when RUN ended on its own: it exited, and no signal ended it
   (`finding/ended-by-signal?`)."
  [run]
  (and (= :exited (get run :outcome)) (not (finding/ended-by-signal? run))))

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

(defn- ^{:stratum 0} run-dirs
  "The names a linter run in DIR may print for it, longest first: DIR as
   given, without a `/` at its end, and for a run on CTX's host its real
   path, with relative parts and symbolic links resolved, which is what a
   program that asks where it runs is told. Only a name that starts at
   the root and is not the root is one: a relative name is not what a
   program prints, and `/` alone is in every path. A capsule's directory
   is not the host's to resolve."
  [ctx dir]
  (let [given (str/replace (str dir) #"/+$" "")
        real  (when-not (get ctx :execution/execute-fn) (.getCanonicalPath (io/file (str dir))))]
    (->> [given real]
         (filter #(some->> % (re-matches #"/.+")))
         distinct
         (sort-by count >))))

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
  "The warning, worded by MESSAGE-KEY, for LINTER's run over FILES when
   the base reports all of it. LINES are the whole run's: a linter says
   beside its findings how to clear them."
  [message-key linter files lines]
  (let [id      (get linter :id)
        output  (finding/cut finding/max-output-chars (str/join "\n" lines))
        message (messages/t message-key {:linter (name id) :output output})]
    {:type    :lint-base-findings
     :linter  id
     :files   files
     :message message}))

(defn- ^{:stratum 0} base-noted
  "ERROR with the base's own LINES after its output, worded by MESSAGE-KEY
   and cut to what the per-denial limit leaves after ERROR's message."
  [message-key error lines]
  (let [room   (max 0 (- finding/max-output-chars (count (get error :message))))
        output (finding/cut room (str/join "\n" lines))]
    (update error :message str "\n\n" (messages/t message-key {:output output}))))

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

(defn ^{:stratum 1} export!
  "BASE's tree, written where CTX's checkout is, as {:dir d :tree t}: T
   holds the files and D, its parent, is what `remove!` deletes. Nil when
   the export fails."
  [ctx base]
  (when-let [dir (some-> (git-change/run ctx ["sh" "-c" export-script "sh" base]) str/trim not-empty)]
    (when (str/starts-with? dir "/")
      {:dir dir :tree (str dir "/tree")})))

(defn- ^{:stratum 1} base-run
  "LINTER's run over BASE-FILES in the base tree that EXPORT (a delay)
   holds, or nil when there is no export or that run did not end on its
   own."
  [ctx export linter base-files]
  (when-let [tree (get @export :tree)]
    (let [run (command/run-linter (tree-ctx ctx tree) linter base-files)]
      (when (finished? run)
        run))))

(defn- ^{:stratum 1} fileless-failure?
  "True when RUN ended on its own and printed LINES, none of which names
   one of FILES: nothing shows it read them."
  [files run lines]
  (and (finished? run) (seq lines) (not (names-file? files lines))))

(defn- ^{:stratum 1} shared-failure?
  "True when BASE-RAN, the linter's run in EXPORT's tree, failed, names
   none of FILES and printed each of LINES, the run's in CTX's checkout,
   at least as often. Lines are compared as `finding/failure-key` reads
   them, each without its own run's directory under any of its names
   (`run-dirs`). A digit that differs tells two failures apart: it may
   be part of a name."
  [ctx export files lines base-ran]
  (when base-ran
    (let [head-key   (partial finding/failure-key (run-dirs ctx (git-change/checkout-path ctx)))
          base-key   (partial finding/failure-key (run-dirs ctx (get @export :tree)))
          base-lines (output-lines base-ran)]
      (and (not (finding/passed? base-ran))
           (not (names-file? files base-lines))
           (empty? (:kept (split-by-base head-key (frequencies (map base-key base-lines)) lines)))))))

(defn- ^{:stratum 1} finding-entries
  "`outcome`'s entries for a RUN with findings (LINES, keyed by HEAD-KEY),
   given what the base comparison read."
  [linter files run head-key lines {:keys [base-files base-ran new-files failed?]}]
  (let [base-key   (partial line-key (printed-paths base-files))
        base-lines (output-lines base-ran)
        base-found (filterv (comp vector? base-key) base-lines)
        printed?   (set (remove vector? (map base-key base-lines)))
        {:keys [kept excused]} (split-by-base head-key (frequencies (map base-key base-found)) lines)
        [sure other] (if failed? (new-file-split head-key (printed-paths new-files) kept) [[] kept])
        lint-error (partial finding/run-error finding/lint-kind linter)
        error      #(let [e (lint-error files (kept-run run %))]
                      (if (seq base-found) (base-noted :lint/base-had e base-found) e))]
    (cond
      (and (seq excused) (every? (comp printed? head-key) kept))
      [(base-warning :lint/base-findings linter files lines)]

      (empty? sure)
      [(cond-> (if (seq base-found) (error kept) (lint-error files run))
         failed? (assoc :check/from-failed-read true))]

      :else
      (cond-> [(lint-error new-files (kept-run run sure))]
        (seq other) (conj (assoc (error other) :check/from-failed-read true))))))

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
   run could excuse those, so they are an error of their own, unmarked.
   A RUN that ended on its own, printed lines and names none of FILES is
   compared too: when every read returned and the base run fails the same
   way (`shared-failure?`), the linter cannot run here, and the error is
   one of `finding/cannot-run-kind`, which carries :check/unfinished. Any
   other such RUN keeps its plain error, marked :check/from-failed-read
   too when the export or a `base-has?` read returned nil: a base run
   given only the files whose read returned settles nothing."
  [ctx base export linter files run]
  (let [head-key   (partial line-key (printed-paths files))
        lines      (output-lines run)
        findings?  (and (finished? run) (some (comp vector? head-key) lines))
        compare?   (or findings? (fileless-failure? files run lines))
        has        (when compare? (mapv (partial base-has? ctx base) files))
        base-files (filterv some? (map #(when %2 %1) files has))
        new-files  (filterv some? (map #(when (false? %2) %1) files has))
        base-ran   (when (seq base-files) (base-run ctx export linter base-files))
        failed?    (or (some nil? has) (and (seq base-files) (nil? (get @export :tree))))
        compared   {:base-files base-files :base-ran base-ran :new-files new-files :failed? failed?}]
    (cond
      findings?
      (finding-entries linter files run head-key lines compared)

      (and (not failed?) (shared-failure? ctx export files lines base-ran))
      [(finding/run-error finding/cannot-run-kind linter files run)]

      :else
      [(cond-> (finding/run-error finding/lint-kind linter files run)
         failed? (assoc :check/from-failed-read true))])))

(defn ^{:stratum 2} repository-outcome
  "The gate entry for the failed RUN of a LINTER declared `:scope
   :repository`: FILES only decided that it ran. It runs again in the base
   tree (EXPORT, a delay), given the FILES that BASE holds as regular
   files. A warning when that run failed too and printed each of RUN's
   lines, unchanged, at least as often; else an error showing the lines
   the base run lacks, then the ones it shares. A run that did not end on
   its own keeps every line, and so does one whose base run passed. When
   the export or a `base-has?` read returned nil, so the base was not
   compared, the error is marked :check/from-failed-read."
  [ctx base export linter files run]
  (let [lines      (output-lines run)
        has        (when (finished? run) (mapv (partial base-has? ctx base) files))
        base-files (when has (filterv some? (map #(when %2 %1) files has)))
        base-ran   (when base-files (base-run ctx export linter base-files))
        base-lines (when (and base-ran (not (finding/passed? base-ran))) (output-lines base-ran))
        failed?    (or (some nil? has) (and has (nil? (get @export :tree))))
        {:keys [kept excused]} (split-by-base identity (frequencies base-lines) lines)]
    (if (and (seq excused) (empty? kept))
      (base-warning :lint/repository-base-failed linter files lines)
      (cond-> (if (seq excused)
                (base-noted :lint/repository-base-shared (finding/run-error finding/lint-kind linter files (kept-run run kept)) excused)
                (finding/run-error finding/lint-kind linter files run))
        failed? (assoc :check/from-failed-read true)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (split-by-base (partial line-key #{"src/a.clj"})
                 {["src/a.clj" "SL003 file uses 4 distinct layers (max 3)"] 1}
                 ["src/a.clj:40:1: SL003 file uses 4 distinct layers (max 3)"])
  :leave-this-here)
