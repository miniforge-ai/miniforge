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
   capsule prints the linter's exit status on a line of its own once the
   linter has ended (`ended-line`). That status is the linter's; without
   the line, there is none."
  (:require [ai.miniforge.gate.shell-quote :as shell-quote]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ended-line
  "The line the capsule's shell prints on stderr once a linter has ended
   with exit STATUS. TOKEN, a UUID of that one call, keeps it apart from
   anything else on stderr."
  [token status]
  (str "\nminiforge: lint call " token " ended with exit " status "\n"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} command-line
  "ARGV as a shell command line that then prints TOKEN's `ended-line`,
   unless ARGV never started. A shell reports a program it cannot start as
   126 or 127, codes a program can also exit with, so for those two it
   looks for the program."
  [token argv]
  (str (shell-quote/command-line argv) " && s=0 || s=$?\n"
       "case $s in 126|127) [ -x \"$(command -v " (shell-quote/command-line (take 1 argv)) ")\" ] || exit $s;; esac\n"
       "printf " (shell-quote/command-line [(ended-line token "%s")]) " \"$s\" >&2"))

(defn ^{:stratum 1} outcome
  "RESULT, an executor's answer for TOKEN's `command-line`, in subprocess's
   outcome shape. With the `ended-line` the exit is the one it names,
   whatever became of the call after. Without it the linter was stopped at
   its deadline, was interrupted, was stopped for its output's size, or
   never ran to its end. Its output is what the executor had read
   (`:captured`) when it had to end the call itself."
  [token result]
  (let [message {:stderr (get-in result [:error :message])}
        read    (get result :captured (merge message (get result :data)))
        text    (str (get read :stderr))
        [line status] (re-find (re-pattern (ended-line token "(\\d+)")) text)
        output  {:out (str (get read :stdout))
                 :err (cond-> text line (str/replace-first line "\n"))}]
    (cond
      line                                    (assoc output :outcome :exited :exit (parse-long status))
      (get result :timed-out?)                (assoc output :outcome :timed-out)
      (.isInterrupted (Thread/currentThread)) (assoc output :outcome :interrupted)
      (get result :output-limit?)             (assoc output :outcome :overflowed)
      :else                                   (assoc output :outcome :not-started))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-bounded
  "ARGV through CTX's executor, in the capsule's workdir, stopped after
   TIMEOUT-MS: its `outcome`."
  [ctx argv timeout-ms]
  (let [token   (str (random-uuid))
        exec!   (get ctx :execution/execute-fn)
        workdir (get ctx :execution/capsule-workdir)
        opts    (cond-> {:timeout-ms timeout-ms} workdir (assoc :workdir workdir))]
    (outcome
     token
     (try+
       (exec! (get ctx :execution/executor)
              (get ctx :execution/environment-id)
              (command-line token argv)
              opts)
       (catch Object _
         {:error {:message (ex-message (:throwable &throw-context))}})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (println (command-line (random-uuid) ["sh" "lint.sh" "src/a.clj"]))
  :leave-this-here)
