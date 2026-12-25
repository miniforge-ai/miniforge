;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-time-limit
  "The wall-clock limit of a governed run. N11 §2.2 requires a capsule to
   enforce its task's timeout and stop itself when it expires. The runner
   computes the limit and its deadline before it acquires the capsule,
   gives the limit to the capsule, which stops itself once the limit has
   passed, and fails the run when the deadline passes. A local run has
   no limit."
  (:require [ai.miniforge.clock.interface :as clock]
            [ai.miniforge.workflow.runner-defaults :as defaults]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ms-per-second
  "Milliseconds per second: the workflow config and the runner default
   are in seconds, the deadline is in epoch milliseconds."
  1000)

(defn ^{:stratum 0} expired?
  "True when TIME-LIMIT (a run's :run-time-limit, or nil) has a deadline
   at or before NOW-MS."
  [time-limit now-ms]
  (boolean (some-> (get time-limit :deadline-ms) (<= now-ms))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-run-time-limit
  "OPTS with :run-time-limit {:time-limit-ms limit :deadline-ms deadline}
   for a governed run started at NOW-MS. The limit is WORKFLOW's
   [:workflow/config :max-total-time-seconds], else the runner default
   (`defaults/governed-time-limit-seconds`); the deadline is NOW-MS plus
   the limit. OPTS that do not mark the run :governed are returned
   unchanged."
  [workflow opts now-ms]
  (if (= :governed (get opts :execution-mode))
    (let [limit-ms (* ms-per-second
                      (get-in workflow [:workflow/config :max-total-time-seconds]
                              (defaults/governed-time-limit-seconds)))]
      (assoc opts :run-time-limit {:time-limit-ms limit-ms
                                   :deadline-ms   (+ now-ms limit-ms)}))
    opts))

(defn ^{:stratum 1} deadline-passed?
  "True when CONTEXT's run has a time limit (a governed run) and its
   deadline has passed."
  [context]
  (expired? (:execution/time-limit context) (clock/now-ms)))

(defn ^{:stratum 1} limit-seconds
  "TIME-LIMIT's limit in whole seconds, for the timeout message."
  [time-limit]
  (quot (get time-limit :time-limit-ms 0) ms-per-second))

(comment ::governed-time-limit)
