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
(ns ai.miniforge.pr-lifecycle.monitor-loop
  "PR monitor loop orchestration.

   Cycle machinery (CycleResult, run-cycle, classify/route helpers) lives in
   monitor-loop-cycle; this namespace contains only the loop driver (3 layers)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.messages :as msg]
   [ai.miniforge.pr-lifecycle.monitor-events :as mevents]
   [ai.miniforge.pr-lifecycle.monitor-loop-cycle :as mlc]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]))

;------------------------------------------------------------------------------ Layer 0

;; The :pr-monitor/{loop-started,cycle-completed,loop-stopped} events emitted
;; below are defined in monitor_events/monitor-event-types (this group's source
;; of truth); no new event types are introduced here.
;;
;; Bus caveat: emissions go to monitor.config's :event-bus. When that is a fresh
;; events/create-event-bus atom it is an in-memory SIDE bus, not the persisted
;; workflow stream under ~/.miniforge/events — callers (e.g. the observe phase)
;; must pass the workflow bus for these events to be durable. The wiring here is
;; correct regardless of which bus is supplied.
(def ^{:stratum 0} create-monitor
  "Compatibility alias for monitor creation."
  state/create-monitor)

(def ^{:stratum 0} run-cycle
  "Run one poll → classify → route cycle for a single PR.
   Delegates to monitor-loop-cycle/run-cycle; re-exported here for callers
   (including tests) that import monitor-loop directly."
  mlc/run-cycle)

(defn- ^{:stratum 0} retry-after-poll-error!
  "Log a failed open-PR poll and wait one interval. Returns true: retry."
  [logger poll-interval-ms pr-result]
  (when logger
    (log/warn logger :pr-monitor :loop/poll-prs-failed
              {:message "Failed to poll open PRs — retrying"
               :data {:error (:error pr-result)}}))
  (Thread/sleep poll-interval-ms)
  true)

(defn- ^{:stratum 0} stop-when-no-open-prs!
  "Stop the loop because no open PRs were found. Records :no-open-prs as
   stop reason. Returns false: do not poll again."
  [monitor logger]
  (when logger
    (log/info logger :pr-monitor :loop/no-open-prs
              {:message "No open PRs found — stopping monitor loop"}))
  (swap! monitor assoc :running? false :stop-reason :no-open-prs)
  false)

(defn- ^{:stratum 0} log-cycle-stop
  [logger pr cycle-result]
  (when (and (:stopped? cycle-result) logger)
    (log/info logger :pr-monitor :loop/pr-budget-stopped
              {:message (str "PR #" (:pr/number pr)
                             " stopped: "
                             (:stop-reason cycle-result))})))

(defn- ^{:stratum 0} finalize-loop-iteration!
  "Advance cycle counter, record timestamp, and emit an iteration-level heartbeat.
   prs-polled is the count of PRs processed in this iteration.
   The nil pr-number distinguishes this iteration-level event from the per-PR
   cycle-completed events emitted in run-cycle."
  [monitor prs-polled]
  ;; Use the swap! return value for :iteration — re-reading @monitor would be a
  ;; second, non-atomic read that could observe a different :cycles.
  (let [updated (swap! monitor (fn [state-map]
                                 (-> state-map
                                     (update :cycles inc)
                                     (assoc :last-cycle-at (java.util.Date.)))))]
    (state/emit! monitor (mevents/cycle-completed nil {:iteration (:cycles updated)
                                                       :prs-polled prs-polled}))))

(defn- ^{:stratum 0} continue-loop!
  "Wait one interval while the loop is running. Returns true to poll
   again, nil once the loop has been stopped."
  [monitor poll-interval-ms]
  (when (:running? @monitor)
    (Thread/sleep poll-interval-ms)
    true))

(defn ^{:stratum 0} stop-monitor-loop
  "Stop a running monitor loop gracefully. Records :manual-stop as stop reason."
  [monitor]
  (swap! monitor assoc :running? false :stop-reason :manual-stop))

(defn ^{:stratum 0} monitor-running?
  "Check if the monitor loop is currently running."
  [monitor]
  (:running? @monitor))

(defn ^{:stratum 0} monitor-evidence
  "Get current evidence from the monitor."
  [monitor]
  (:evidence @monitor))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} step-monitor-loop!
  "Poll PRs once and run a cycle for each. Returns true when the loop
   should poll again.

   Which PRs are watched:
   - When :pr-numbers is present in the monitor config (a non-nil set), only
     those specific PR numbers are fetched — closed/merged PRs are dropped
     automatically by poller/poll-prs.
   - Otherwise all open PRs authored by `author` are watched via
     poller/poll-open-prs.

   In both cases: a failed poll goes to retry-after-poll-error!, an empty
   :prs result stops the loop via stop-when-no-open-prs!, and a non-empty
   :prs result runs a cycle for each PR then finalize-loop-iteration!
   and continue-loop!."
  [monitor author]
  (let [{:keys [poll-interval-ms logger worktree-path pr-numbers]} (:config @monitor)]
    (when (:running? @monitor)
      (let [pr-result (if pr-numbers
                        (poller/poll-prs worktree-path pr-numbers)
                        (poller/poll-open-prs worktree-path author))]
        (cond
          (dag/err? pr-result)
          (retry-after-poll-error! logger poll-interval-ms pr-result)

          (empty? (:prs (:data pr-result)))
          (stop-when-no-open-prs! monitor logger)

          :else
          ;; Count PRs actually processed, short-circuiting if the loop is
          ;; stopped mid-iteration, so :prs-polled reflects work done rather
          ;; than the open-PR count returned by the poller.
          (let [prs       (:prs (:data pr-result))
                processed (reduce (fn [n pr]
                                    (if (:running? @monitor)
                                      (do
                                        ;; Inlined from run-pr-cycle! to stay
                                        ;; within the 3-layer SL003 budget.
                                        (when (:running? @monitor)
                                          (try
                                            (log-cycle-stop logger pr (run-cycle monitor pr))
                                            (catch Exception e
                                              (when logger
                                                (log/error logger :pr-monitor :loop/cycle-error
                                                           {:message "Error in monitor cycle"
                                                            :data {:pr-number (:pr/number pr)
                                                                   :error (.getMessage e)}})))))
                                        (inc n))
                                      (reduced n)))
                                  0 prs)]
            (finalize-loop-iteration! monitor processed)
            (continue-loop! monitor poll-interval-ms)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-monitor-loop
  "Run the PR monitor loop continuously until stopped.

   Emits loop-started on entry and loop-stopped on exit (covering all exit
   paths — no-open-prs, manual stop, or normal completion). The stop reason
   is written to the monitor atom by whichever path triggers the exit."
  [monitor author]
  (let [{:keys [logger]} (:config @monitor)]
    ;; Clear any :stop-reason from a prior run on this atom so loop-stopped
    ;; reports THIS run's reason (nil → :completed at exit), not a stale one.
    (swap! monitor assoc :running? true :started-at (java.util.Date.) :stop-reason nil)
    (state/log-loop-start! monitor author)
    (state/emit! monitor (mevents/loop-started nil (:config @monitor)))
    ;; Inline of run-steps!: repeat step-monitor-loop! with recur until it
    ;; returns falsy. The named-loop form avoids stack growth (the original
    ;; recursive step-chain would overflow on long-running monitors).
    (loop []
      (when (step-monitor-loop! monitor author)
        (recur)))
    (state/emit! monitor (mevents/loop-stopped nil (get @monitor :stop-reason :completed)))
    (when logger
      (log/info logger :pr-monitor :loop/stopped
                {:message (msg/system-t :loop/stopped {})
                 :data {:cycles (:cycles @monitor)}}))
    (let [evidence (:evidence @monitor)]
      (merge evidence
             {:cycles (:cycles @monitor)
              :duration-hours (when-let [started (:started-at @monitor)]
                                (/ (double (- (System/currentTimeMillis)
                                              (.getTime ^java.util.Date started)))
                                   3600000.0))}))))
