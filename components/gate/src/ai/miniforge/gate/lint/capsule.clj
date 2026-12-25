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
(ns ai.miniforge.gate.lint.capsule
  "Running a linter inside a task's capsule, through an executor, with an
   outcome in `subprocess/run-bounded`'s shape.

   An executor answers with an exit code whatever happened: the linter's
   own, or the runtime CLI's when the container is gone, the call was
   interrupted or no such program is installed. So the shell in the
   capsule prints `ended-mark` once the linter has ended, and an exit
   code without it is not the linter's."
  (:require [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ended-mark
  "The line the capsule's shell prints on stderr once the linter has
   ended, with the newline that sets it apart from the linter's output."
  "\nminiforge: the linter ended\n")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} command-line
  "ARGV as a shell command line that ends with ARGV's exit code, having
   printed `ended-mark` unless ARGV never started. A shell reports a
   program it cannot start as 126 or 127, codes a program can also exit
   with, so for those two it looks for the program."
  [argv]
  (str (shell-quote/command-line argv) " && s=0 || s=$?\n"
       "case $s in 126|127) [ -x \"$(command -v " (shell-quote/command-line (take 1 argv)) ")\" ] || exit $s;; esac\n"
       "printf '%s' " (shell-quote/command-line [ended-mark]) " >&2\n"
       "exit $s"))

(defn ^{:stratum 1} outcome
  "RESULT, an executor's answer for a `command-line`, in subprocess's
   outcome shape. Without the mark the linter was interrupted, was stopped
   for its output's size, or never ran to its end."
  [result]
  (let [data   (get result :data)
        exit   (get data :exit-code)
        text   (str (get data :stderr (get-in result [:error :message])))
        ended? (str/includes? text ended-mark)
        output {:out (str (get data :stdout))
                :err (str/replace-first text ended-mark "\n")}]
    (cond
      (get result :timed-out?)                   (assoc output :outcome :timed-out)
      ended?                                     (assoc output :outcome :exited :exit exit)
      (.isInterrupted (Thread/currentThread))    (assoc output :outcome :interrupted)
      (= subprocess/output-limit-exit-code exit) (assoc output :outcome :overflowed)
      :else                                      (assoc output :outcome :not-started))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-bounded
  "ARGV through CTX's executor, in the capsule's workdir, stopped after
   TIMEOUT-MS: its `outcome`."
  [ctx argv timeout-ms]
  (let [exec!   (get ctx :execution/execute-fn)
        workdir (get ctx :execution/capsule-workdir)
        opts    (cond-> {:timeout-ms timeout-ms} workdir (assoc :workdir workdir))]
    (outcome
     (try+
       (exec! (get ctx :execution/executor)
              (get ctx :execution/environment-id)
              (command-line argv)
              opts)
       (catch Object _
         {:error {:message (ex-message (:throwable &throw-context))}})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (println (command-line ["sh" "lint.sh" "src/a.clj"]))
  :leave-this-here)
