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
(ns ai.miniforge.bb-task-classpath.core
  "Load-check the entry namespaces of bb.edn tasks that carry
   :extra-paths.

   A task's :extra-paths list is a hand-maintained classpath: when an
   entry namespace's require chain grows a component the list doesn't
   cover, the task breaks at namespace load on main with no CI signal
   (third occurrence: PR #1640, after #1626 and the mcp-context-server
   additions). This check reconstructs each such task's classpath in a
   fresh Babashka process and requires its entry namespaces — load
   only, no task execution. The full report names the :extra-paths
   entries that hold a namespace the classpath lacks (see the remedy
   namespace).

   Layer 0: spec extraction, child-program generation, the lines a
            failed check prints, and the exit of a check a signal ended
   Layer 1: one task's check, the lines it prints, and the exit code of
            every check
   Layer 2: checking every task"
  (:require [ai.miniforge.bb-task-classpath.failure :as failure]
            [ai.miniforge.bb-task-classpath.messages :as msg]
            [ai.miniforge.bb-task-classpath.remedy :as remedy]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} check-specs
  "One check spec per task declaring both :extra-paths and :requires.
   Root :paths/:deps are merged in because bb puts them on every
   task's classpath. Sorted by task name for stable output."
  [bb-edn]
  (->> (:tasks bb-edn)
       (filter (fn [[task-name task]]
                 (and (symbol? task-name)
                      (map? task)
                      (seq (:extra-paths task))
                      (seq (:requires task)))))
       (map (fn [[task-name task]]
              {:task       task-name
               :paths      (vec (concat (:paths bb-edn) (:extra-paths task)))
               :deps       (merge {} (:deps bb-edn) (:extra-deps task))
               :namespaces (mapv first (:requires task))}))
       (sort-by (comp str :task))
       vec))

(defn ^{:stratum 0} load-program
  "Program for a fresh bb process: reconstruct the task's classpath,
   then require its entry namespaces. The path separator is resolved
   in the child so the program is portable across platforms. When a step
   throws, the child prints to stderr a line break, so output a require left
   unended stays apart, then one EDN map under failure/failure-key of each
   exception's message and its data's file as text (EDN cannot read a
   java.io.File), and exits 1. Catching :sci/error makes Babashka name the
   file of the form that threw; line and column, which edits move, are dropped."
  [{:keys [paths deps namespaces]}]
  (binding [*print-meta* true]
    (pr-str
     `(try
        (babashka.deps/add-deps '{:deps ~deps})
        (babashka.classpath/add-classpath
         (str/join (System/getProperty "path.separator") ~paths))
        (require ~@(map (fn [n] (list 'quote n)) namespaces))
        (catch ^:sci/error Throwable failure#
          (letfn [(file-text# [cause#] (some-> (:file (ex-data cause#)) str))
                  (cause-data# [cause#] {:message (ex-message cause#)
                                         :file    (file-text# cause#)})
                  (chain-data# [e#] (mapv cause-data# (take-while some? (iterate ex-cause e#))))]
            ;; Bound, not left to their roots: code the require loaded may have set them.
            (binding [*out* *err* *print-namespace-maps* false *print-length* nil *print-level* nil
                      *print-readably* true *print-meta* false *print-dup* false]
              (println)
              (prn {~failure/failure-key (chain-data# failure#)}))
            (System/exit 1)))))))

(def ^{:stratum 0} first-signal-exit
  "The lowest exit code of a process a signal ended: 128 plus the signal."
  128)

(defn ^{:stratum 0} failure-lines
  "The lines check-all! prints under REPORT for a task whose entry namespaces
   did not load: a header; the output's non-blank lines without REPO-ROOT's
   path, the child's failure line shown as its cause-lines; under :findings,
   those cause-lines alone if any, else every output line, each after the
   task's name so two tasks' causes differ; and for a namespace the failure
   chain, or with none the output, says Babashka could not locate, a line
   naming the src directory of each brick holding it when :extra-paths lack
   one, or under :findings one saying what to add, whether a brick holds it."
  [report repo-root bb-edn-path {:keys [task exit out err] listed :paths}]
  (let [chain     (failure/failure-chain err)
        missing   (remedy/missing-resource (if chain
                                             (str/join "\n" (map :message chain))
                                             (str out "\n" err)))
        paths     (some->> missing (remedy/extra-paths-for repo-root))
        lacking?  (some (complement (set listed)) paths)
        findings? (= :findings report)
        path-list (str/join " " (map pr-str paths))
        lines-of  #(->> (remedy/without-root repo-root %)
                        str/split-lines
                        (remove str/blank?))
        causes    (some->> chain (failure/cause-lines repo-root) seq)
        err-lines (cond->> (lines-of err) causes (remove failure/failure-line?))
        output    (concat (lines-of out) err-lines causes)
        cause     #(msg/system :log/entry-namespaces-cause {:task task :cause %})
        shown     (cond
                    (not findings?) output
                    causes          (map cause causes)
                    :else           (map cause output))]
    (cond-> (into [(msg/system :log/entry-namespaces-failed {:task task :exit exit})]
                  shown)
      (and findings? missing)        (conj (msg/system :log/extra-paths-hint {:task task :file bb-edn-path}))
      (and lacking? (not findings?)) (conj (msg/system :log/extra-paths-remedy
                                                       {:task task :file bb-edn-path :paths path-list})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-task!
  [repo-root spec]
  (let [{:keys [exit out err]} (shell/with-sh-dir repo-root
                                 (shell/sh "bb" "-e" (load-program spec)))]
    (assoc spec :exit exit :out out :err err)))

(defn ^{:stratum 1} task-lines
  "The lines check-all! prints under REPORT for one task's check RESULT:
   failure-lines when its entry namespaces did not load; else a line naming
   the task, or none under :findings, so a task that loads adds no line."
  [report repo-root bb-edn-path {:keys [task exit] :as result}]
  (cond
    (not (zero? exit))   (failure-lines report repo-root bb-edn-path result)
    (= :findings report) []
    :else                [(msg/system :log/entry-namespaces-loaded {:task task})]))

(defn ^{:stratum 1} exit-code
  "check-all!'s exit code for the check RESULTS: 0 when every task's entry
   namespaces load; the highest exit of a check a signal ended, so a
   caller sees that the checks did not all finish; else 1. An exit below
   zero, as Windows gives for a crashed process, is a failure."
  [results]
  (let [exits   (map :exit results)
        highest (reduce max 0 exits)]
    (cond
      (every? zero? exits)            0
      (<= first-signal-exit highest) highest
      :else                           1)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-all!
  "Load-check every bb.edn task declaring both :extra-paths and
   :requires (a task relying solely on root :requires has no entry
   namespaces of its own to check). Prints each task's task-lines under
   :report, :full or the lint gate's :findings; returns exit-code's code."
  [{:keys [repo-root bb-edn-path report]
    :or   {repo-root "." bb-edn-path "bb.edn" report :full}}]
  (let [bb-edn  (edn/read-string (slurp (io/file repo-root bb-edn-path)))
        results (mapv (partial check-task! repo-root) (check-specs bb-edn))]
    (run! println (mapcat (partial task-lines report repo-root bb-edn-path) results))
    (exit-code results)))
