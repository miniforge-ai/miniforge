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
(ns ai.miniforge.cli.workflow-runner.max-time
  "`mf run --max-time`: the time limit of one governed run, which it and
   its capsule stop at, and the runs it starts stop no later than (N11
   §2.2). It takes the place of the workflow's
   [:workflow/config :max-total-time-seconds] and of the runner default
   (`workflow/with-run-time-limit`). A run that is not governed has no
   time limit, so --max-time is refused there."
  (:require
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value-pattern
  "A --max-time value: a positive whole number, with no leading zero, then
   an optional unit."
  #"([1-9][0-9]*)([mh]?)")

(def ^{:stratum 0} unit-seconds
  "Seconds in one of each --max-time unit; no unit is seconds."
  {""  1
   "m" 60
   "h" 3600})

(defn ^{:stratum 0} refuse!
  "Throw an :anomalies/incorrect anomaly with catalog text MESSAGE-KEY,
   and PARAMS as its data."
  [message-key params]
  (response/throw-anomaly! :anomalies/incorrect (messages/t message-key params) params))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refuse-for!
  "Refuse OPTS' --max-time, when it has one, for a run with no time limit,
   with catalog text MESSAGE-KEY saying why."
  [opts message-key]
  (when-some [value (get opts :max-time)]
    (refuse! message-key {:value value})))

(defn ^{:stratum 1} parse-seconds
  "VALUE, a --max-time value, in seconds: a positive whole number of
   seconds, or one with an m or h suffix, such as 90m or 6h. Refuses
   anything else, and a limit of more than LONGEST seconds, the longest a
   run can have, naming both."
  [value longest]
  (if-let [[_ digits unit] (re-matches value-pattern (str value))]
    (let [seconds (*' (bigint digits) (get unit-seconds unit))]
      (if (<= seconds longest)
        (long seconds)
        (refuse! :run/max-time-too-large {:value value :seconds seconds :longest longest})))
    (refuse! :run/max-time-invalid {:value value})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} max-time-seconds
  "OPTS' --max-time in seconds, for a run in MODE whose limit can be at
   most LONGEST seconds; nil without one. Refused for a run in any mode
   but :governed, which has no time limit for it to set."
  [opts mode longest]
  (when-some [value (get opts :max-time)]
    (when-not (= :governed mode)
      (refuse! :run/max-time-governed-only {:value value :mode (name mode)}))
    (parse-seconds value longest)))

(comment ::max-time)
