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
(ns ai.miniforge.pr-lifecycle.ci-monitor
  "CI status monitoring for PRs.

   Polls GitHub for CI check status (via `ci-checks`) and emits events
   when checks complete (pass or fail)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.ci-checks :as ci-checks]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.logging.interface :as log]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; CI status types
(def ^{:stratum 0} ci-statuses
  "Possible CI check statuses."
  #{:pending    ; Checks running
    :success    ; All checks passed
    :failure    ; One or more checks failed
    :neutral    ; Checks completed with neutral status
    :cancelled  ; Checks were cancelled
    :timed-out  ; Checks timed out
    :unknown})  ; Could not determine status

(def ^{:stratum 0} terminal-statuses
  "CI statuses that indicate checks are complete."
  #{:success :failure :neutral :cancelled :timed-out})

;; Monitoring loop
(defn ^{:stratum 0} create-ci-monitor
  "Create a CI monitor for a PR.

   Arguments:
   - dag-id: DAG run ID
   - run-id: Run instance ID
   - task-id: Task ID
   - pr-number: PR number
   - worktree-path: Path to git worktree

   Options:
   - :poll-interval-ms - Polling interval (default 30000)
   - :timeout-ms - Total timeout (default 3600000 = 1 hour)
   - :event-bus - Event bus for publishing events

   Returns monitor state atom."
  [dag-id run-id task-id pr-number worktree-path
   & {:keys [poll-interval-ms timeout-ms event-bus]
      :or {poll-interval-ms 30000 timeout-ms 3600000}}]
  (atom {:dag-id dag-id
         :run-id run-id
         :task-id task-id
         :pr-number pr-number
         :worktree-path worktree-path
         :poll-interval-ms poll-interval-ms
         :timeout-ms timeout-ms
         :event-bus event-bus
         :status :pending
         :started-at nil
         :last-poll nil
         :polls 0
         :running? false}))

(defn ^{:stratum 0} warn-logs-unavailable!
  "Log that CI failed with no failed-job log to show for it."
  [logger pr-number computed logs]
  (when logger
    (log/warn logger :pr-lifecycle :ci/logs-unavailable
              {:message (messages/system-t :ci/logs-unavailable)
               :data {:pr-number pr-number
                      :failed (mapv :name (:failed computed))
                      :errors (:ci/log-errors logs)}})))

(defn ^{:stratum 0} stop-ci-monitor
  "Stop a running CI monitor."
  [monitor]
  (swap! monitor assoc :running? false))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} poll-ci-status
  "Poll CI status once.

   Arguments:
   - monitor: Monitor state atom
   - logger: Optional logger

   On :failure, also fetches the failed jobs' logs into :ci/logs (nil
   when none could be fetched) and :ci/log-errors. gh serves a run's
   failed-job log only once the whole run has finished, and a fetch can
   fail transiently, so a failure with no log yet polls as :pending while
   other checks are still pending or a fetch failed, and the log is
   fetched again next poll (bounded by the monitor timeout). That
   :pending result still carries :ci/logs and :ci/log-errors, so a caller
   sees why the fetch is being retried. A failure whose checks have no
   GitHub Actions run is terminal at once.

   Returns {:status keyword :checks [...] :event event-or-nil}"
  [monitor logger]
  (let [{:keys [dag-id run-id task-id pr-number worktree-path]} @monitor
        checks-result (ci-checks/get-pr-checks worktree-path pr-number)]

    (swap! monitor assoc
           :last-poll (java.util.Date.)
           :polls (inc (:polls @monitor 0)))

    (if (dag/err? checks-result)
      (do
        (when logger
          (log/warn logger :pr-lifecycle :ci/poll-failed
                    {:message (messages/system-t :ci/poll-failed)
                     :data {:pr-number pr-number
                            :error (select-keys (:error checks-result) [:code :message])}}))
        {:status :unknown :error (:error checks-result)})

      (let [{:keys [checks pending?]} (:data checks-result)
            computed (cond-> (ci-checks/compute-ci-status checks)
                       pending? (assoc :status :pending))
            logs (when (= :failure (:status computed))
                   (ci-checks/get-check-logs worktree-path (:failed computed)))
            logs-not-ready? (and logs
                                 (nil? (:ci/logs logs))
                                 (or (seq (:pending computed)) (seq (:ci/log-errors logs))))
            status (if logs-not-ready? :pending (:status computed))
            prev-status (:status @monitor)]

        ;; Update monitor state
        (swap! monitor assoc :status status :last-checks computed)

        (when (and (= :failure status) (nil? (:ci/logs logs)))
          (warn-logs-unavailable! logger pr-number computed logs))

        ;; Generate event if status changed to terminal
        (when (and (not= prev-status status)
                   (contains? terminal-statuses status))
          (when logger
            (log/info logger :pr-lifecycle :ci/status-changed
                      {:message "CI status changed"
                       :data {:pr-number pr-number
                              :from prev-status
                              :to status}})))

        (cond-> {:status status
                 :checks computed
                 :event (when (contains? terminal-statuses status)
                          (if (= status :success)
                            (events/ci-passed dag-id run-id task-id pr-number nil)
                            (events/ci-failed dag-id run-id task-id pr-number nil
                                              (str "Failed checks: "
                                                   (str/join ", "
                                                             (map :name (:failed computed)))))))}
          logs
          (merge logs))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-ci-monitor
  "Run the CI monitor until checks complete or timeout.

   Arguments:
   - monitor: Monitor state atom
   - logger: Optional logger

   Options:
   - :on-poll - Callback (fn [poll-result]) after each poll
   - :on-complete - Callback (fn [final-status]) when complete

   Returns final status map."
  [monitor logger & {:keys [on-poll on-complete]}]
  (let [{:keys [poll-interval-ms timeout-ms event-bus]} @monitor
        start-time (System/currentTimeMillis)]

    (swap! monitor assoc :running? true :started-at (java.util.Date.))

    (when logger
      (log/info logger :pr-lifecycle :ci/monitor-started
                {:message "CI monitor started"
                 :data {:pr-number (:pr-number @monitor)
                        :timeout-ms timeout-ms}}))

    (loop []
      (let [elapsed (- (System/currentTimeMillis) start-time)
            poll-result (poll-ci-status monitor logger)]

        ;; Call poll callback
        (when on-poll
          (on-poll poll-result))

        ;; Publish event if generated
        (when-let [event (:event poll-result)]
          (when event-bus
            (events/publish! event-bus event logger)))

        (cond
          ;; Terminal status reached
          (contains? terminal-statuses (:status poll-result))
          (do
            (swap! monitor assoc :running? false)
            (when on-complete
              (on-complete poll-result))
            poll-result)

          ;; Timeout
          (>= elapsed timeout-ms)
          (do
            (swap! monitor assoc :running? false :status :timed-out)
            (when logger
              (log/warn logger :pr-lifecycle :ci/timeout
                        {:message "CI monitor timed out"
                         :data {:pr-number (:pr-number @monitor)
                                :elapsed-ms elapsed}}))
            {:status :timed-out :timeout true})

          ;; Continue polling
          :else
          (do
            (Thread/sleep poll-interval-ms)
            (recur)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a CI monitor
  (def monitor
    (create-ci-monitor
     (random-uuid) (random-uuid) (random-uuid)
     123 "/path/to/repo"
     :poll-interval-ms 10000))

  ;; Poll once
  (poll-ci-status monitor nil)

  ;; Compute status from checks
  (ci-checks/compute-ci-status
   [{:name "tests" :state "SUCCESS" :bucket "pass"}
    {:name "lint" :state "FAILURE" :bucket "fail"}
    {:name "build" :state "IN_PROGRESS" :bucket "pending"}])
  ; => {:status :failure :passed [{...}] :failed [{...}] :pending [{...}]}

  ;; Run until complete (would block in real use)
  ;; (run-ci-monitor monitor nil :on-poll println)

  :leave-this-here)
