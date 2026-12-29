;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-time-limit
  "The wall-clock limit of a governed run. N11 §2.2 requires a capsule to
   enforce its task's timeout and stop itself when it expires. The runner
   computes the limit and its deadline before it acquires the capsule,
   gives the deadline to the capsule, which stops itself by then, and
   fails the run when the deadline passes. A run whose opts already carry
   a deadline keeps it when it is earlier, or when the run sets no limit
   of its own. A local run has no limit of its own."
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

(defn- ^{:stratum 0} sets-own-limit?
  "True when OPTS or WORKFLOW give a run a limit of its own: OPTS'
   :max-time-seconds (`mf run --max-time`) or WORKFLOW's
   [:workflow/config :max-total-time-seconds]."
  [workflow opts]
  (or (contains? opts :max-time-seconds)
      (contains? (get workflow :workflow/config) :max-total-time-seconds)))

(defn ^{:stratum 0} bound-wait-ms
  "WAIT-MS cut to the time CONTEXT's run has left before its deadline, 0
   once it has passed. Unchanged for a run with no time limit."
  [context wait-ms]
  (if-let [deadline (get-in context [:execution/time-limit :deadline-ms])]
    (max 0 (min wait-ms (- deadline (clock/now-ms))))
    wait-ms))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} longest-limit-seconds
  "The longest limit, in seconds, of a run started at NOW-MS: one whose
   deadline in epoch milliseconds still fits in a long."
  [now-ms]
  (quot (- Long/MAX_VALUE now-ms) ms-per-second))

(defn ^{:stratum 1} with-run-time-limit
  "OPTS with :run-time-limit {:time-limit-ms limit :deadline-ms deadline}
   for a run started at NOW-MS. A governed run's own deadline is NOW-MS
   plus OPTS' :max-time-seconds (`mf run --max-time`), else WORKFLOW's
   [:workflow/config :max-total-time-seconds], else the runner default,
   6 hours (`defaults/governed-time-limit-seconds`), which applies only
   when OPTS carry no deadline. A :run-time-limit already in OPTS, a
   parent run's or the one the CLI set before it acquired the capsule, is
   kept when its deadline is earlier, or when the run sets no limit of its
   own: a run another run started stops at that run's deadline, or sooner
   when its own limit ends first, and never outlives it. The limit, which
   the timeout message reports, is the time from the run's start to the
   deadline. The start is NOW-MS, or the :run-started-ms an earlier call
   for the same run put in OPTS, such as the CLI's before the capsule's
   setup. A run that another run started has its own opts, so its start
   is its own, and its limit is 0 or less when it starts after its
   parent's deadline. OPTS with neither are returned unchanged: a
   local run has no limit of its own. A capsule is given the deadline
   (`runner-outcome/capsule-deadline-ms`), and its executor the time left
   when it launches."
  [workflow opts now-ms]
  (let [given     (get-in opts [:run-time-limit :deadline-ms])
        own       (when (and (= :governed (get opts :execution-mode))
                             (or (nil? given) (sets-own-limit? workflow opts)))
                    (let [limit-ms (* ms-per-second
                                      (get opts :max-time-seconds
                                           (get-in workflow [:workflow/config :max-total-time-seconds]
                                                   (defaults/governed-time-limit-seconds))))]
                      ;; The longest --max-time, checked a moment earlier
                      ;; (`longest-limit-seconds`), ends at the latest deadline a long holds.
                      (+ now-ms (min limit-ms (- Long/MAX_VALUE now-ms)))))
        deadlines (keep identity [own given])]
    (if (seq deadlines)
      (let [deadline (apply min deadlines)
            started  (get opts :run-started-ms now-ms)]
        (assoc opts
               :run-started-ms started
               :run-time-limit {:time-limit-ms (- deadline started)
                                :deadline-ms   deadline}))
      opts)))

(defn ^{:stratum 1} deadline-passed?
  "True when CONTEXT's run has a time limit (a governed run, or a run one
   started) and its deadline has passed."
  [context]
  (expired? (:execution/time-limit context) (clock/now-ms)))

(defn ^{:stratum 1} limit-seconds
  "TIME-LIMIT's limit in whole seconds, for the timeout message."
  [time-limit]
  (max 0 (quot (get time-limit :time-limit-ms 0) ms-per-second)))

(comment ::governed-time-limit)
