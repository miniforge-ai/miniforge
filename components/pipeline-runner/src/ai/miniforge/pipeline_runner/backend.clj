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
(ns ai.miniforge.pipeline-runner.backend
  "The local execution backend, and backend selection. The local backend
   checks each submitted plan as `pipeline-plan/encode` does, binds it and
   runs it with `execute-pipeline` on a thread of its own. It keeps each
   run in memory, so a run does not survive the process. Plain try:
   pipeline-runner has no slingshot dependency (rule 211)."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.pipeline-plan.interface :as plan]
            [ai.miniforge.pipeline-runner.interface.backend :as backend]
            [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.pipeline-runner.run :as run]
            [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} select-backend
  "The backend registered under `kind` in `backends`, a map of kind to
   backend, or an `:unsupported` anomaly naming the kinds there are. There
   is no default: a caller that wants the local backend names it, and a
   nil kind is refused even when `backends` has a nil key."
  [backends kind]
  (or (when (some? kind) (get backends kind))
      (let [known (vec (sort-by pr-str (keys backends)))]
        (anomaly/anomaly :unsupported
                         (msg/t :run/backend-unknown {:kind kind :known known})
                         {:backend/kind  kind
                          :backend/known known}))))

(defn- ^{:stratum 0} not-found [execution-id]
  (anomaly/anomaly :not-found
                   (msg/t :run/execution-unknown {:id execution-id})
                   {:execution/id execution-id}))

(defn- ^{:stratum 0} run-status
  "A finished run's status: its pipeline run's, or :failed for a result
   with none, as when validation, preflight or binding refused the plan."
  [result]
  (get-in result [:pipeline-run :pipeline-run/status] :failed))

(defn- ^{:stratum 0} cancel-requested?
  "True once `flag` is set, or when `caller-cancelled?`, the caller's own
   :cancelled? fn, answers true. A caller with none, or nil, cancels only
   through the flag. The flag is read again after the caller's fn returns,
   so a cancel acknowledged while that fn ran still stops the next stage."
  [flag caller-cancelled?]
  (or @flag
      (and (some? caller-cancelled?)
           (true? (caller-cancelled?)))
      @flag))

(defn- ^{:stratum 0} failed-run
  "A failed result for run `id`, whose message `message-key` fills in from
   the id and from `e`'s message when there is an `e`."
  [message-key id e]
  (let [message (when e (or (ex-message e) (.getName (class e))))]
    (schema/failure :pipeline-run
                    (msg/t message-key {:id id :message message})
                    {:execution/id id})))

(defn- ^{:stratum 0} timeout-problem
  "An `:invalid-input` anomaly unless `timeout-ms` is a whole number of
   milliseconds, 0 or more, that fits a long, as a timed wait takes one."
  [timeout-ms]
  (when-not (and (integer? timeout-ms) (<= 0 timeout-ms Long/MAX_VALUE))
    (anomaly/anomaly :invalid-input
                     (msg/t :run/timeout-invalid {:value (pr-str timeout-ms)})
                     {:execution/timeout-ms timeout-ms})))

(defn- ^{:stratum 0} wait-for
  "The run's result once it is delivered within `timeout-ms`, ::running
   when it is not, or ::interrupted when the waiting thread is interrupted.
   An interrupt sets the thread's interrupt flag again, so the caller still
   sees it."
  [result timeout-ms]
  (try
    (deref result (long timeout-ms) ::running)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      ::interrupted)))

(defn- ^{:stratum 0} new-entry []
  {:phase       (atom :pending)
   :cancel-flag (atom false)
   :result      (promise)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} entry-status [{:keys [phase result]}]
  (if (realized? result)
    (run-status @result)
    @phase))

(defn- ^{:stratum 1} run-entry!
  "Bind `plan` with the worker's bind fn and run it, delivering the result,
   with :execution/id set to the plan's run id, to the entry's promise.
   execute-pipeline gives its pipeline run an id of its own, so
   :execution/id is the id `status` and `await-result` take. A bind or run
   that throws an Exception or a failed assert ends the run :failed with
   the error's message. Any other error leaves a result too, a run that
   ended without one, so no caller waits on it forever; the error then
   ends the thread."
  [{:keys [bind connectors context]} plan {:keys [phase cancel-flag result]}]
  (let [id (:plan/run-id plan)]
    (reset! phase :executing)
    (try
      (deliver result
               (let [bound (bind plan)]
                 (if (schema/failed? bound)
                   (assoc bound :execution/id id)
                   (assoc (run/execute-pipeline (:pipeline bound)
                                                connectors
                                                (assoc context :cancelled? (partial cancel-requested? cancel-flag (:cancelled? context))))
                          :execution/id id))))
      (catch Exception e
        (deliver result (failed-run :run/execution-error id e)))
      (catch AssertionError e
        (deliver result (failed-run :run/execution-error id e)))
      (finally
        (deliver result (failed-run :run/execution-no-result id nil))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} local-backend
  "A backend that runs each plan in this process. `worker` is {:bind
   (fn [plan]) :connectors {...} :context {...}}; bind returns
   schema/success with :pipeline, or a schema/failure that becomes the
   run's result. A run starts at submit, on a new thread named
   pipeline-run-<its run id>."
  [worker]
  (let [runs (atom {})]
    (reify backend/ExecutionBackend
      (submit [_ plan]
        (let [encoded (plan/encode plan)]
          (if (anomaly/anomaly? encoded)
            encoded
            (let [id     (:plan/run-id plan)
                  entry  (new-entry)
                  stored (get (swap! runs #(if (contains? % id) % (assoc % id entry))) id)]
              (when (identical? stored entry)
                (.start (Thread. ^Runnable (fn [] (run-entry! worker plan entry))
                                 (str "pipeline-run-" id))))
              {:execution/id id}))))
      (status [_ execution-id]
        (if-let [entry (get @runs execution-id)]
          {:execution/id     execution-id
           :execution/status (entry-status entry)}
          (not-found execution-id)))
      (await-result [_ execution-id timeout-ms]
        (if-let [{:keys [result]} (get @runs execution-id)]
          (or (timeout-problem timeout-ms)
              (let [value (wait-for result timeout-ms)]
                (case value
                  ::running     (anomaly/anomaly :timeout
                                                 (msg/t :run/execution-timeout {:id execution-id :ms timeout-ms})
                                                 {:execution/id execution-id})
                  ::interrupted (anomaly/anomaly :unavailable
                                                 (msg/t :run/await-interrupted {:id execution-id})
                                                 {:execution/id execution-id})
                  value)))
          (not-found execution-id)))
      (cancel [this execution-id]
        (if-let [{:keys [cancel-flag]} (get @runs execution-id)]
          (do (reset! cancel-flag true)
              (backend/status this execution-id))
          (not-found execution-id))))))

(comment
  (select-backend {:local (local-backend {:bind identity :connectors {} :context {}})} :remote))
