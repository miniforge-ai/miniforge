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
   only, no task execution.

   Layer 0: spec extraction, child-program generation, and the exit of a
            check a signal ended
   Layer 1: one task's check, and the exit code of every check
   Layer 2: checking every task"
  (:require [ai.miniforge.bb-task-classpath.messages :as msg]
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
   in the child so the program is portable across platforms."
  [{:keys [paths deps namespaces]}]
  (->> [(list 'babashka.deps/add-deps (list 'quote {:deps deps}))
        (list 'babashka.classpath/add-classpath
              (list 'clojure.string/join
                    '(System/getProperty "path.separator")
                    paths))
        (cons 'require (map (fn [n] (list 'quote n)) namespaces))]
       (map pr-str)
       (str/join " ")))

(def ^{:stratum 0} first-signal-exit
  "The lowest exit code of a process a signal ended: 128 plus the signal."
  128)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-task!
  [repo-root spec]
  (let [{:keys [exit out err]} (shell/with-sh-dir repo-root
                                 (shell/sh "bb" "-e" (load-program spec)))]
    (assoc spec :exit exit :out out :err err)))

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
   namespaces of its own to check). Prints one line per task (plus
   captured output on failure) and returns exit-code's code for the
   checks."
  [{:keys [repo-root bb-edn-path]
    :or   {repo-root "." bb-edn-path "bb.edn"}}]
  (let [bb-edn  (edn/read-string (slurp (io/file repo-root bb-edn-path)))
        results (mapv (partial check-task! repo-root) (check-specs bb-edn))]
    (doseq [{:keys [task exit out err]} results]
      (if (zero? exit)
        (println (msg/system :log/entry-namespaces-loaded {:task task}))
        (do (println (msg/system :log/entry-namespaces-failed {:task task :exit exit}))
            (doseq [s [out err] :when (not (str/blank? s))]
              (println s)))))
    (exit-code results)))
