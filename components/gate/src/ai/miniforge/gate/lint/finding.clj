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
(ns ai.miniforge.gate.lint.finding
  "What one declared linter's run means for the :lint gate: nothing
   when it exited 0, else one gate error naming the linter, the files it
   was given, and its output verbatim, which the implementer's next prompt
   renders as the repair instruction. The :format gate reads its
   formatters' runs the same way, under its own error type and messages
   (`run-error`'s kind).

   Every other ending denies too: a timeout, an overflow, an interrupt, a
   command that could not start, a signal such as an out-of-memory kill. A
   repo that declares a check gets it, like the pre-commit hook a human
   commit runs. An error for a linter that never finished says nothing
   about the code, so it carries `:check/unfinished`, the reason without
   the linter's output, and no phase asks the implementer to fix it
   (`phase.interface.gate`). Nor does the error for a linter that fails
   the same way on the base commit and names none of its files: it cannot
   run here (`cannot-run-kind`)."
  (:require [ai.miniforge.gate.messages :as messages]
            [clojure.string :as str])
  (:import (java.util.regex Pattern)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private finding-line
  "A finding as linters print it, `path:line:message` or
   `path:line:column:message`, capturing the path and the message."
  #"(.+?):\d+(?::\d+)?:\s*(.*)")

(def ^{:stratum 0} ^:private uuid-text
  "A UUID as a tool prints one. Each run prints its own: babashka names a
   failed task's namespace `user-<uuid>` in its stack trace."
  #"\p{XDigit}{8}(?:-\p{XDigit}{4}){3}-\p{XDigit}{12}")

(def ^{:stratum 0} max-output-chars
  "Most characters of a linter's output one denial carries (64 Ki). The
   host path already caps each stream; this also bounds an executor's
   output, which arrives uncapped."
  (* 64 1024))

(def ^{:stratum 0} lint-kind
  "How a declared linter's failed run reads: its gate error's type, the
   denial message for each way the run can end other than exit 0
   (`:killed` for an exit a signal caused, which never says anything about
   the code either), and the endings that say nothing about the code
   (`:unfinished`): the
   linter was stopped at its deadline or by an interrupt, never started,
   or lost the capsule it ran in. An overflowed one printed findings until
   it was stopped."
  {:type       :lint-failed
   :messages   {:exited      :lint/failed
                :overflowed  :lint/failed
                :timed-out   :lint/timed-out
                :interrupted :lint/interrupted
                :not-started :lint/not-started
                :killed      :lint/killed}
   :unfinished #{:timed-out :interrupted :not-started}})

(def ^{:stratum 0} first-signal-exit
  "The lowest exit code of a process a signal ended: 128 plus the signal."
  128)

(defn ^{:stratum 0} passed?
  "True when RUN exited 0."
  [run]
  (and (= :exited (get run :outcome)) (zero? (get run :exit))))

(defn ^{:stratum 0} cut
  "TEXT cut to LIMIT characters, with a note saying so when it is."
  [limit text]
  (if (> (count text) limit)
    (str (subs text 0 limit) "\n" (messages/t :lint/output-cut {:chars limit}))
    text))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} positioned-key
  "[path message] when LINE is a finding on one of the PRINTED paths, else
   nil."
  [printed line]
  (when-let [[_ path message] (re-matches finding-line line)]
    (when (contains? printed path)
      [path message])))

(defn ^{:stratum 1} failure-key
  "LINE of a failed run as runs in two directories compare it: without
   any of DIRS, the names of the directory its run happened in, and
   without any UUID. Both change from run to run and say nothing about
   why it failed. A name is taken out where a path names that directory,
   not where a longer name starts with it: `/ws/app-tools`, a directory
   beside `/ws/app`, is another one, and both runs print it alike."
  [dirs line]
  (let [without #(str/replace %1 (re-pattern (str (Pattern/quote %2) "(?![\\w-])")) "")]
    (str/replace (reduce without line dirs) uuid-text "")))

(def ^{:stratum 1} cannot-run-kind
  "`lint-kind` for a linter that cannot run here: its run exits non-zero
   the same way on the base commit, so the exit says nothing about the
   code either, and the error carries `:check/unfinished`."
  (-> lint-kind
      (assoc-in [:messages :exited] :lint/cannot-run)
      (update :unfinished conj :exited)))

(defn ^{:stratum 1} ended-by-signal?
  "True when a signal ended RUN, such as an out-of-memory kill. It printed
   only part of what it would have."
  [run]
  (and (= :exited (get run :outcome)) (<= first-signal-exit (get run :exit))))

(defn- ^{:stratum 1} output-text
  "RUN's stdout then stderr, trimmed, cut to `max-output-chars`."
  [run]
  (cut max-output-chars (str/trim (str/join "\n" (remove str/blank? [(get run :out) (get run :err)])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-error
  "The gate error of KIND (shaped as `lint-kind`) for LINTER's RUN over
   PATHS, or nil when it passed."
  [kind linter paths run]
  (when-not (passed? run)
    ;; :output last: placeholders fill in map order, so a {linter} in the
    ;; linter's own output is never filled.
    (let [outcome (get run :outcome)
          params  {:linter     (name (get linter :id))
                   :command    (str/join " " (get linter :command))
                   :timeout-ms (get run :timeout-ms)
                   :exit       (get run :exit)
                   :output     (output-text run)}
          killed? (ended-by-signal? run)
          text    #(str/trim (messages/t (get-in kind [:messages (if killed? :killed outcome)]) %))
          message (text params)
          reason  (text (assoc params :output ""))]
      (cond-> {:type    (get kind :type)
               :linter  (get linter :id)
               :files   paths
               :exit    (get run :exit)
               :message message}
        (or killed? (contains? (get kind :unfinished) outcome)) (assoc :check/unfinished reason)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (run-error lint-kind
             {:id :stratum-lint :command ["bb" "lint:stratum-files"]}
             ["src/a.clj"]
             {:outcome :exited :exit 1
              :out "src/a.clj:40:1: SL003 file uses 4 distinct layers (max 3); split the namespace or extract a component"})
  :leave-this-here)
