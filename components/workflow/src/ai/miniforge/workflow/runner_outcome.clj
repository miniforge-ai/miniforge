;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.workflow.runner-outcome
  "Project pipeline failures, completion warnings, and output evidence."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.clock.interface :as clock]
            [ai.miniforge.dag-executor.interface :as dag-exec]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.context :as ctx]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner-time-limit :as time-limit]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} make-execution-error
  "Build a canonical execution error map."
  [error-type msg & [extra]]
  (cond-> {:type error-type :message msg}
    extra (merge extra)))

(defn ^{:stratum 0} terminal-state?
  "Check if workflow is in terminal state: completed, completed with
   warnings, failed or cancelled. `phase/succeeded?` reads :completed
   only, and a run completed with warnings has ended too: the machine is
   :completed, and `ctx/sync-machine-projections` reports it as
   :completed-with-warnings."
  [context]
  (or (phase/succeeded? context)
      (= :completed-with-warnings (:execution/status context))
      (phase/failed? context)
      (ctx/cancelled? context)))

(defn- ^{:stratum 0} resolve-runtime-class
  "Return a TaskExecutor runtime class; absent or unsupported values have no class."
  [executor]
  (when (satisfies? dag-exec/TaskExecutor executor)
    (dag-exec/executor-type executor)))

(defn- ^{:stratum 0} timeout-details
  "The message and data of the timeout of a run with RUN-LIMIT, its
   :run-time-limit."
  [run-limit]
  {:message (messages/t :status/pipeline-timeout {:seconds (time-limit/limit-seconds run-limit)})
   :data    (select-keys run-limit [:time-limit-ms :deadline-ms])})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} timeout-anomaly
  "The timeout of a run with RUN-LIMIT as an :anomalies.executor/timeout
   anomaly, for a deadline that passed before the run had a context to
   fail: before or during capsule acquisition. EXTRA adds data."
  [run-limit extra]
  (let [{:keys [message data]} (timeout-details run-limit)]
    (response/make-anomaly :anomalies.executor/timeout message
                           (merge {:execution/error-type :pipeline-timeout
                                   :timeout/run-limit data}
                                  extra))))

(defn- ^{:stratum 1} pipeline-failure
  "CONTEXT failed: an execution error of ERROR-TYPE with MESSAGE, plus
   EXTRA's keys when given, and a response-chain failure of CATEGORY
   with DATA."
  ([context error-type category message data]
   (pipeline-failure context error-type category message data nil))
  ([context error-type category message data extra]
   (-> context
       (update :execution/errors conj (make-execution-error error-type message extra))
       (update :execution/response-chain
               response/add-failure :pipeline category (assoc data :error message))
       (ctx/transition-to-failed))))

(defn ^{:stratum 1} extract-output
  "Synthesize :execution/output from completed pipeline context.
   Includes N11 §9.1 evidence fields. Returns the `ctx/returned-context`."
  [ctx]
  (let [phase-results (:execution/phase-results ctx)
        current-phase (ctx/active-or-last-phase ctx)
        image-digest  (get-in ctx [:execution/environment-metadata :image-digest])]
    (assoc (ctx/returned-context ctx) :execution/output
           (cond-> {:artifacts              (:execution/artifacts ctx)
                    :phase-results          phase-results
                    :last-phase-result      (get phase-results current-phase)
                    :status                 (:execution/status ctx)
                    :evidence/execution-mode  (get ctx :execution/mode :local)
                    :evidence/runtime-class   (resolve-runtime-class (:execution/executor ctx))
                    :evidence/task-started-at (:execution/started-at ctx)
                    :evidence/task-finished-at (java.time.Instant/now)}
             image-digest (assoc :evidence/image-digest image-digest)))))

(defn ^{:stratum 1} initial-context-anomaly->failed-context
  [workflow input opts context-anomaly]
  (-> (ctx/create-context workflow input opts)
      (update :execution/errors conj
              (make-execution-error :initial-context-anomaly
                                    (:anomaly/message context-anomaly)
                                    {:data (:anomaly/data context-anomaly)
                                     :anomaly context-anomaly}))
      (ctx/transition-to-failed)))

(defn ^{:stratum 1} validate-completion
  "Warn when a succeeded workflow produced no results."
  [final-ctx]
  (if (and (phase/succeeded? final-ctx)
           (empty? (:execution/artifacts final-ctx))
           (empty? (:execution/phase-results final-ctx)))
    (let [ctx' (-> final-ctx
                   (update :execution/errors conj
                           (make-execution-error :empty-completion
                                                 (messages/t :status/empty-completion))))]
      (if (:execution/fsm-machine ctx')
        (-> ctx'
            (assoc :execution/completed-with-warnings? true)
            (ctx/sync-machine-projections))
        (assoc ctx' :execution/status :completed-with-warnings)))
    final-ctx))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handle-empty-pipeline
  "Handle error case of empty pipeline."
  [context]
  (pipeline-failure context :empty-pipeline :anomalies.workflow/empty-pipeline
                    (messages/t :status/no-phases) {}))

(defn ^{:stratum 2} handle-max-phases-exceeded
  "Handle error case of max phases exceeded."
  [context max-phases]
  (pipeline-failure context :max-phases-exceeded :anomalies.workflow/max-phases
                    (messages/t :status/max-phases {:max-phases max-phases})
                    {:max-phases max-phases}))

(defn ^{:stratum 2} handle-phase-retry-exhausted
  "Runaway guard: the same phase has run in too many consecutive pipeline
   iterations (in-place retries — e.g. implement re-entering on every agent
   stall). Fail the workflow loud with a typed anomaly so the loop stops now
   instead of grinding up to `max-phases` iterations (hours of tokens)."
  [context phase retries]
  (pipeline-failure context :phase-retries-exhausted :anomalies.workflow/phase-retries-exhausted
                    (messages/t :status/phase-retries-exhausted
                                {:phase (name phase) :retries retries})
                    {:phase phase :retries retries}))

(defn ^{:stratum 2} handle-pipeline-timeout
  "A run passed the deadline of RUN-LIMIT, its :run-time-limit
   (`time-limit/with-run-time-limit`). Its capsule stops itself by the
   same deadline (N11 §2.2), so the run fails with a :timeout anomaly
   instead of starting another phase. EXTRA adds data, such as the
   :timeout/cause of a timeout in acquisition (`call-before-deadline`)."
  ([context run-limit] (handle-pipeline-timeout context run-limit {}))
  ([context run-limit extra]
   (let [{:keys [message data]} (timeout-details run-limit)
         data (merge data extra)]
     (pipeline-failure context :pipeline-timeout :anomalies.executor/timeout message data
                       {:data data :anomaly (anomaly/anomaly :timeout message data)}))))

(defn ^{:stratum 2} capsule-deadline-ms
  "The :deadline-ms to give a capsule acquired now for a run with
   RUN-LIMIT: the run's deadline. The capsule's executor turns it into the
   time left as the capsule launches, so the capsule stops itself by then
   (N11 §2.2). nil without a limit. When the deadline has already passed
   it throws the run's timeout (`timeout-anomaly`), and nothing launches."
  [run-limit]
  (when-let [deadline (get run-limit :deadline-ms)]
    (if (time-limit/expired? run-limit (clock/now-ms))
      (throw+ (timeout-anomaly run-limit {}))
      deadline)))

(defn ^{:stratum 2} call-before-deadline
  "[(F) nil] for F, a step that runs before the run has a context, such as
   capsule acquisition, or [result timeout] when the run's deadline passed
   before or during it. The timeout is the run's (`timeout-anomaly`). When
   F returned after RUN-LIMIT's deadline, result is what it returned, for
   the caller to release. When F threw the timeout, or threw another
   anomaly after the deadline, whose category becomes :timeout/cause,
   result is nil and F's own cleanup has run. Any other throw is rethrown."
  [run-limit f]
  (try+
    (let [result (f)]
      [result (when (time-limit/expired? run-limit (clock/now-ms))
                (timeout-anomaly run-limit {}))])
    (catch [:execution/error-type :pipeline-timeout] thrown
      [nil thrown])
    (catch map? thrown
      (if (time-limit/expired? run-limit (clock/now-ms))
        [nil (timeout-anomaly run-limit {:timeout/cause (get thrown :anomaly/category)})]
        (throw+)))))

(defn ^{:stratum 2} acquisition-timeout
  "The run's timeout (`timeout-anomaly`) for a capsule acquisition that
   returned FAILURE, an error result, after RUN-LIMIT's deadline had
   passed; FAILURE's error code becomes :timeout/cause. nil before the
   deadline or without a limit: the failure is then the acquisition's
   own. For a caller whose acquisition returns errors as results;
   `call-before-deadline` handles thrown ones."
  [run-limit failure]
  (when (time-limit/expired? run-limit (clock/now-ms))
    (timeout-anomaly run-limit {:timeout/cause (get-in failure [:error :code])})))

(comment ::runner-outcome)
