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
  "Which of a gate check's calls through `git-change/run` ended without
   exiting. `watched` runs the check with an empty set in its context, and
   `git-change/run` adds the ending of each such call to it (`noted`). A
   namespace of its own because stratum lint allows three layers per file."
  (:require [ai.miniforge.gate.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unfinished-outcomes
  "The ways a call ends without exiting, in `subprocess/run-bounded`'s
   terms: stopped at its deadline, stopped past the capture limit, or
   interrupted."
  #{:timed-out :overflowed :interrupted})

(def ^{:stratum 0} ^:private reason-key
  "The catalog key saying how a call ended without exiting."
  {:timed-out   :git-change/timed-out
   :overflowed  :git-change/overflowed
   :interrupted :git-change/interrupted})

(defn ^{:stratum 0} watched
  "[result outcomes]: CHECK's result on CTX with an empty ::unfinished set
   added, and the outcomes `noted` under it."
  [ctx check]
  (let [seen (atom #{})]
    [(check (assoc ctx ::unfinished seen)) @seen]))

(defn ^{:stratum 0} unfinished?
  "True when a call watched under CTX (`watched`) has so far ended without
   exiting."
  [ctx]
  (boolean (some-> (get ctx ::unfinished) deref seq)))

(defn ^{:stratum 0} watch-of
  "CTX's ::unfinished set alone: the context for a call that runs in this
   process's directory, not where CTX's checkout is, and is still watched."
  [ctx]
  (select-keys ctx [::unfinished]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} noted
  "R, a call's result, after its :outcome is added to CTX's ::unfinished
   set (see `watched`) when it is one of `unfinished-outcomes`."
  [ctx r]
  (let [outcome (get r :outcome)
        seen    (get ctx ::unfinished)]
    (when (and seen (contains? unfinished-outcomes outcome))
      (swap! seen conj outcome))
    r))

(defn ^{:stratum 1} reason
  "Why a call that ended with OUTCOME, under a deadline of TIMEOUT-MS, has
   no output: the catalog's text for it."
  [timeout-ms outcome]
  (messages/t (get reason-key outcome) {:timeout-ms timeout-ms}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (watched {} (fn [ctx] (noted ctx {:outcome :timed-out}) :result))
  :leave-this-here)
