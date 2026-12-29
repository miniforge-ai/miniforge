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
(ns ai.miniforge.gate.git-change-watch
  "Which of a gate check's calls through `git-change/run` gave no answer:
   ended without exiting, could not start, or exited outside the exits its
   caller reads as answers. `watched` runs the check with an empty set in
   its context, and `git-change/run` adds the ending of each such call to
   it (`noted`). A namespace of its own because stratum lint allows three
   layers per file."
  (:require [ai.miniforge.gate.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unfinished-outcomes
  "The ways a call ends without exiting, in `subprocess/run-bounded`'s
   terms: stopped at its deadline, stopped past the capture limit, or
   interrupted."
  #{:timed-out :overflowed :interrupted})

(def ^{:stratum 0} ^:private reason-key
  "The catalog key for a call that did not exit, by how it ended."
  {:timed-out   :git-change/timed-out
   :overflowed  :git-change/overflowed
   :interrupted :git-change/interrupted
   :not-started :git-change/not-started})

(defn ^{:stratum 0} ending
  "How R, a call's result from `git-change-runner/attempt`, ended when it
   gave no answer: its :outcome when it did not exit, :not-started for a
   nil R (an executor that threw), or [:exited n] for an exit outside
   ANSWERS. Nil for an exit in ANSWERS."
  [r answers]
  (let [outcome (get r :outcome :not-started)
        exit    (get r :exit)]
    (cond
      (not= :exited outcome)       outcome
      (contains? answers exit)     nil
      :else                        [:exited exit])))

(defn ^{:stratum 0} watched
  "[result endings]: CHECK's result on CTX with an empty ::unfinished set
   added, and the endings `noted` under it."
  [ctx check]
  (let [seen (atom #{})]
    [(check (assoc ctx ::unfinished seen)) @seen]))

(defn ^{:stratum 0} unfinished?
  "True when a call watched under CTX (`watched`) has so far given no
   answer (`ending`)."
  [ctx]
  (boolean (some-> (get ctx ::unfinished) deref seq)))

(defn ^{:stratum 0} watch-of
  "CTX's ::unfinished set alone: the context for a call that runs in this
   process's directory, not where CTX's checkout is, and is still watched."
  [ctx]
  (select-keys ctx [::unfinished]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} noted
  "R, a call's result, after its `ending` is added to CTX's ::unfinished
   set (see `watched`) when it gave no answer, ANSWERS being the exits
   its caller reads as answers."
  [ctx r answers]
  (let [ended (ending r answers)
        seen  (get ctx ::unfinished)]
    (when (and seen ended)
      (swap! seen conj ended))
    r))

(defn ^{:stratum 1} watched-within
  "[result endings]: CHECK's result on CTX, a part of a watched check, and
   the endings `noted` for the part's own calls, which CTX's watch also
   gets, so the check still counts them. With no watch in CTX, CHECK runs
   on CTX unwatched and the endings are empty."
  [ctx check]
  (if-let [seen (get ctx ::unfinished)]
    (let [[result endings] (watched ctx check)]
      (swap! seen into endings)
      [result endings])
    [(check ctx) #{}]))

(defn ^{:stratum 1} reason
  "Why a call that ended with ENDING (`ending`), under a deadline of
   TIMEOUT-MS, gave no answer: the catalog's text for it. An outcome the
   catalog does not name reads as not started."
  [timeout-ms ending]
  (if (vector? ending)
    (messages/t :git-change/exited {:exit (second ending)})
    (messages/t (get reason-key ending :git-change/not-started) {:timeout-ms timeout-ms})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (watched {} (fn [ctx] (noted ctx {:outcome :exited :exit 128} #{0}) :result))
  :leave-this-here)
