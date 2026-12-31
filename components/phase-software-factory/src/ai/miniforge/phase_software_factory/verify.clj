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
(ns ai.miniforge.phase-software-factory.verify
  "Verification phase interceptor.

   Runs the test suite directly inside the executor environment.
   No tester agent: the implementer wrote both source and test files;
   this phase validates them by running the test suite.
   Default gates: [:lint :tests-pass :policy-verify]"
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.clock.interface :as clock]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase.interface.gate :as phase-gate]
            [ai.miniforge.workspace.interface :as workspace]
            [ai.miniforge.phase-software-factory.gap-wiring :as gap-wiring]
            [ai.miniforge.phase-software-factory.phase-config :as phase-config]
            [ai.miniforge.phase-software-factory.messages :as messages]
            [ai.miniforge.phase-software-factory.phase-terminal :as phase-terminal]
            [ai.miniforge.phase-software-factory.run-control :as run-control]
            [ai.miniforge.phase-software-factory.verify.output :as output]
            [ai.miniforge.phase-software-factory.verify.output-config :as output-config]
            [ai.miniforge.phase-software-factory.verify.result :as result]
            [ai.miniforge.phase-software-factory.verify.registration :as registration]
            [ai.miniforge.subprocess.interface :as subprocess]
            [babashka.process :as process]
            [babashka.fs :as fs]
            [clojure.string :as str])
  (:import (java.util.concurrent Semaphore TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} parse-test-output
  "Parse a test runner's summary; the runner's exit code remains authoritative."
  output/parse-test-output)

(def ^{:stratum 0} default-config
  "Phase defaults loaded from config/phase/defaults.edn."
  (phase-config/defaults-for :verify))

(defn- ^{:stratum 0} gate-output
  "Verify's canonical :output, the artifact its gates validate: the test
   verdict. The code under test stays in the implement phase's artifact."
  [passed?]
  {:verify/tests-passed? (boolean passed?)})

(def ^{:stratum 0} ^:private timeout-message-fragment
  "Substring that marks a non-actionable verify timeout.
   Produced by `run-tests!` when the test command exceeds its deadline,
   and matched by `leave-verify` to skip the redirect-to-implement path
   (retrying implement won't fix a stalled test process)."
  "timed out")

(def ^{:stratum 0} ^:private already-done-statuses
  "Implement result statuses that report the task already done without
   changing code. The :tests-pass gate fails such a claim when no test ran."
  #{:already-implemented :already-satisfied})

(def ^{:stratum 0} default-test-timeout-ms
  "Default wall-clock budget for `run-tests!` before the test process is
   destroyed, so an absent override still bounds the verify phase. A full
   `bb test` of every project takes about 29 min on its own and longer
   beside running agents; 60 min fits it, and still ends a hung test
   process, such as `bb test` blocked on a Docker acquire, within the hour.
   Override per spec via :spec/test-timeout-ms or per phase-config."
  (* 60 60 1000))

(def ^{:stratum 0} ^:private output-settle-ms
  "How long a finished test process's output readers get to reach
   end-of-stream. A grandchild still holding a pipe must not hold the phase,
   so past this the output read so far is used."
  5000)

(defn- ^{:stratum 0} wait-before-deadline-ms
  "WAIT-MS cut to the time left before DEADLINE-MS, the epoch millisecond
   the run must end by, 0 once it has passed; WAIT-MS without one."
  [wait-ms deadline-ms]
  (cond-> wait-ms
    deadline-ms (-> (min (- deadline-ms (clock/now-ms))) (max 0))))

(defn- ^{:stratum 0} drains-settled?
  "True when each of DRAINS' readers reaches end-of-stream within
   SETTLE-MS of now. The readers share the one window, so the wait for
   both is at most SETTLE-MS."
  [drains settle-ms]
  (let [settle-by (+ (clock/now-ms) settle-ms)]
    (every? #(not= ::open (deref (:future %) (max 0 (- settle-by (clock/now-ms))) ::open)) drains)))

(defn- ^{:stratum 0} exited-test-result
  "Results for a test process that exited. Two outcomes fail without
   parsing the output, each marked so the phase summary keeps its message,
   and both go back to implement, since the code under test caused them:

   - `:output-limit?`: a stream passed the capture limit and the process
     was stopped. The message names the limit and shows that stream's start.
   - `:output-unsettled?`: the output was still open `settle-ms` after the
     exit, so a process the tests started holds it and the output is
     incomplete. A summary read so far must not pass the run."
  [cmd exit [out err :as drains] {:keys [settled? settle-ms]}]
  (let [cut   (first (filter subprocess/overflowed? drains))
        text  (subprocess/drained-text (or cut out))
        head  (subs text 0 (min (count text) output-config/verify-error-preview-limit))
        limit (some-> cut subprocess/capture-limit)]
    (cond
      cut            (assoc (result/test-error-result
                             (messages/t :verify/output-limit {:bytes limit :test-cmd cmd :head head}))
                            :output-limit? true)
      (not settled?) (assoc (result/test-error-result
                             (messages/t :verify/output-unsettled {:ms settle-ms :test-cmd cmd :head head}))
                            :output-unsettled? true)
      :else          (output/parse-test-output
                      (str (subprocess/drained-text out) "\n" (subprocess/drained-text err))
                      exit))))

(def ^{:stratum 0} ^:private verify-rate-limit-pattern
  "Pattern for non-actionable verify failures caused by provider throttling."
  #"(?i)rate.?limit|429|you've hit your (?:\w+ )?limit|quota.?exceeded")

(defn- ^{:stratum 0} test-error-result
  "Build a test-results map representing an error (exception, unparseable output, etc.)."
  [message]
  (result/test-error-result message))

(defn- ^{:stratum 0} acquire-test-run-slot!
  "Take one of SLOTS' permits, waiting until one is free, or for at most
   TIME-LEFT-MS, the time left before the run's deadline, when it has
   one. Returns :acquired, :deadline-passed when the deadline came first,
   or :interrupted, with the interrupt flag restored for the caller."
  [^Semaphore slots time-left-ms]
  ;; Plain `try`: no slingshot dependency here (rule 211 exemption a).
  (try
    (cond
      (nil? time-left-ms) (do (.acquire slots) :acquired)
      (.tryAcquire slots (max 0 time-left-ms) TimeUnit/MILLISECONDS) :acquired
      :else :deadline-passed)
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      :interrupted)))

(defn- ^{:stratum 0} bounded-test-timeout
  "TIMEOUT-MS cut to TIME-LEFT-MS, the time left before the run's
   deadline, when the run has one; at least 1 ms. The tests' termination
   begins then: on the host `run-tests!` kills their process tree, and in
   a capsule the supervisor sends TERM first (`unless-run-ended`)."
  [timeout-ms time-left-ms]
  (cond-> timeout-ms
    time-left-ms (-> (min time-left-ms) (max 1))))

(defn- ^{:stratum 0} run-holding-slot
  "Call RUN-TESTS while the caller holds one of SLOTS' permits, and release
   that permit when RUN-TESTS returns or throws."
  [^Semaphore slots run-tests]
  (try
    (run-tests)
    (finally (.release slots))))

(defn- ^{:stratum 0} after-slot-wait
  "Log the time since WAIT-START-MS as the wait for a test-run slot of the
   task and execution in CTX, then call RUN-TESTS with TIMEOUT-MS. Call it
   only as the tests start, as `unless-run-ended` does."
  [ctx wait-start-ms run-tests timeout-ms]
  (let [wait-ms (clock/elapsed-since wait-start-ms)]
    (log/info (get ctx :execution/logger) :verify :verify/test-slot-waited
              {:message (messages/ts :verify/test-slot-waited {:wait-ms wait-ms})
               :data {:verify/slot-wait-ms wait-ms
                      :task/id (get-in ctx [:execution/input :task/id])
                      :execution/id (get ctx :execution/id)}})
    (run-tests timeout-ms)))

(defn ^{:stratum 0} infer-test-command
  "Infer the test command from the repo structure.
   Checks for Cargo.toml (Rust) and package.json (JS), in that order.
   Falls back to 'bb test' (Clojure, or when neither marker is present)."
  [worktree-path]
  (cond
    (fs/exists? (fs/path worktree-path "Cargo.toml")) "cargo test --workspace"
    (fs/exists? (fs/path worktree-path "package.json")) "npm test"
    :else "bb test"))

(defn- ^{:stratum 0} destroy-process-tree!
  "Forcefully kill `proc` and all of its descendants.

   `.destroyForcibly` on a parent `sh -c ...` does NOT propagate to children,
   so the JVM running `bb test` is left orphaned after we time out. Walks the
   descendant tree explicitly (children first, then the parent) so we don't
   leak processes or hold file/port locks across verify runs."
  [^Process proc]
  (try
    (doseq [^java.lang.ProcessHandle child (.. proc descendants (toArray))]
      (try (.destroyForcibly child) (catch Throwable _)))
    (catch Throwable _))
  (try (.destroyForcibly proc) (catch Throwable _)))

(defn- ^{:stratum 0} require-environment-result
  "Return nil when the verify execution environment exists, otherwise return a
   canonical anomaly describing the fail-closed phase entry error."
  [ctx]
  (when-not (get ctx :execution/environment-id)
    (anomaly/sub-anomaly :invalid-input
                         :anomalies.phase/enter-failed
                         (messages/t :verify/no-environment)
                         {:phase :verify
                          :hint (messages/t :verify/no-environment-hint)})))

(defn- ^{:stratum 0} compute-verdict
  "Pick the verdict that should flow on the phase result.

   `:verify/timeout` and `:verify/rate-limited` take priority over
   `:repair-requested` — those failure modes are not code-quality
   issues, so retrying implement is wasted work (this was the
   2026-05-28 dogfood's bottleneck: verify hit a 30-min timeout, the
   loop redirected to implement, implement wrote a recovery, verify
   timed out AGAIN, repeat. The FSM's `:verdict/terminal?` guard now
   short-circuits the loop). `:verify/check-unfinished` comes before it for
   the same reason: the tests passed and no gate found fault, but a check
   never finished."
  [{:keys [phase-failed? on-fail-configured? timeout? rate-limited? check-unfinished?]}]
  (cond
    timeout?
    :verify/timeout

    rate-limited?
    :verify/rate-limited

    check-unfinished?
    :verify/check-unfinished

    (and phase-failed? on-fail-configured?)
    :repair-requested

    phase-failed?
    :exhausted

    :else
    :approved))

(defn- ^{:stratum 0} attach-verify-error
  "Attach the verify error map to the phase result for the evidence
   bundle. Carries the legacy `:timeout?` / `:rate-limited?` flag bits
   too so consumers reading those keys keep working until Phase 4
   removes them."
  [ctx error-message agent-status timeout? rate-limited? gate-failed?]
  (assoc-in ctx [:phase :error]
            {:message       error-message
             :agent-status  agent-status
             :timeout?      timeout?
             :rate-limited? rate-limited?
             :gate-failed?  gate-failed?}))

(defn ^{:stratum 0} error-verify
  "Handle verification phase errors. Retries within budget; on
   exhaustion redirects via `:on-fail` (typically to `:implement`)
   when set, otherwise propagates as a failed phase. Delegates to the
   shared `phase/handle-error` helper."
  [ctx ex]
  (phase/handle-error ctx ex 3))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-result
  [env-id passed? summary metrics]
  (let [phase-result (if passed?
                       (phase/success env-id summary metrics)
                       (phase/error env-id summary summary metrics))]
    (assoc phase-result :output (gate-output passed?))))

(defn- ^{:stratum 1} require-environment!
  "Boundary wrapper around the anomaly-returning
   `require-environment-result`; retained for existing exception callers."
  [ctx]
  (when-let [result (require-environment-result ctx)]
    (throw (ex-info (:anomaly/message result)
                    (:anomaly/data result)))))

(defn ^{:stratum 1} leave-verify
  "Post-processing for verification phase.

   Records test metrics: count, pass rate, coverage.

   Phase 3 (Phase 2b shape generalized to verify): when verification
   fails, attaches a `:phase/verdict` to the result so the FSM's
   verdict-driven guarded `:phase/fail` array (see
   `workflow/fsm/build-phase-state` and
   `workflow/standard-guards-and-actions`) decides between an on-fail
   redirect and a terminal `:failed`. No more `phase/request-redirect`
   — the FSM owns routing.

   `:verify/timeout` and `:verify/rate-limited` are TERMINAL verdicts:
   the FSM bypasses on-fail and lands on `:failed` because retrying
   the implement target wouldn't help (a hung test process is a
   process issue; a provider rate-limit is a quota issue; implementing
   different code doesn't fix either)."
  [ctx]
  (let [start-time (get-in ctx [:phase :started-at])
        end-time (System/currentTimeMillis)
        duration-ms (if start-time (- end-time start-time) 0)
        result (get-in ctx [:phase :result])
        agent-status (:status result)
        gate-failed? (phase-gate/gate-failed? (:phase ctx))
        unfinished-reason (when-not (= :error agent-status)
                            (phase-gate/unfinished-reason (:phase ctx)))
        ;; A parse-error or output-capture failure's message carries
        ;; test output, as does an uncounted run's list of compile or
        ;; workspace errors, which can hold any text: it is never read as a
        ;; timeout or a rate limit.
        output-text? (some #(true? (get-in result [:metrics %]))
                           [:parse-error? :output-limit? :output-unsettled? :compile-errors? :workspace-errors?])
        ;; A run that counted failing tests reports their names and
        ;; counts, never a provider's reply: a test named for rate limits,
        ;; or 429 failures, is not a rate limit. The timeout check stays
        ;; unguarded: a capsule run that timed out can count failures from
        ;; its partial output.
        tests-failed? (pos? (get-in result [:metrics :fail-count] 0))
        timeout? (and (= :error agent-status)
                      (not output-text?)
                      (some-> (get-in result [:error :message])
                              (str/includes? timeout-message-fragment)))
        rate-limited? (and (= :error agent-status)
                           (not output-text?)
                           (not tests-failed?)
                           (let [msg (str (get-in result [:error :message]))]
                             (re-find verify-rate-limit-pattern msg)))
        phase-status (cond
                       gate-failed?                :failed
                       (= :error agent-status)     :failed
                       :else                       :completed)
        metrics (-> (get result :metrics {:tokens 0 :duration-ms duration-ms})
                    (assoc :duration-ms duration-ms))
        iterations (get-in ctx [:phase :iterations] 1)
        on-fail (get-in ctx [:phase-config :on-fail])
        error-message (or (not-empty (get-in result [:error :message]))
                          unfinished-reason
                          (when gate-failed? (messages/t :verify/gate-failed))
                          (messages/t :verify/failed))
        verdict (compute-verdict {:phase-failed?       (= :failed phase-status)
                                  :on-fail-configured? (some? on-fail)
                                  :timeout?            timeout?
                                  :rate-limited?       rate-limited?
                                  :check-unfinished?   (some? unfinished-reason)})
        termination (phase-terminal/derive-termination-reason
                     result {:stalled?      timeout?
                             :rate-limited? rate-limited?})
        updated-ctx (-> ctx
                        (assoc-in [:phase :ended-at] end-time)
                        (assoc-in [:phase :duration-ms] duration-ms)
                        (assoc-in [:phase :status] phase-status)
                        (assoc-in [:phase :metrics] metrics)
                        ;; The runner's :workflow/phase-completed reads the
                        ;; termination reason from the phase map.
                        (update :phase merge termination)
                        (assoc-in [:phase :verdict] verdict)
                        (assoc-in [:phase :result :output :phase/verdict] verdict)
                        (assoc-in [:metrics :verification :duration-ms] duration-ms)
                        (assoc-in [:metrics :verification :repair-cycles] (dec iterations))
                        (update-in [:execution/metrics :tokens] (fnil + 0) (:tokens metrics 0))
                        (update-in [:execution/metrics :cost-usd] (fnil + 0.0) (:cost-usd metrics 0.0))
                        (update-in [:execution/metrics :duration-ms] (fnil + 0) (:duration-ms metrics 0)))
        next-ctx (cond
                   (= :completed phase-status)
                   (update-in updated-ctx [:execution :phases-completed] (fnil conj []) :verify)

                   (= :failed phase-status)
                   (attach-verify-error updated-ctx error-message agent-status
                                        timeout? rate-limited? gate-failed?)

                   :else
                   updated-ctx)]
    ;; Gap-instrument miss recording (T2 s3): best-effort, opt-in, and it
    ;; must never change the outcome it measures. On next-ctx, not ctx:
    ;; gate failures sit on the untouched NAMESPACED [:phase :phase/...]
    ;; keys either way, but the run-tests-error shape only gains its
    ;; [:phase :error] map in attach-verify-error above. Verify has no
    ;; static situation mapping, so its misses classify :uncovered —
    ;; honest: no codex board addresses a failing-verify loop yet.
    (gap-wiring/record-phase-misses! next-ctx :verify)
    (phase/emit-phase-milestone! next-ctx :verify
                                 (merge {:outcome     (phase/outcome result (= :completed phase-status))
                                         :duration-ms duration-ms
                                         :tokens      (get metrics :tokens 0)}
                                        termination))
    next-ctx))

(defn ^{:stratum 1} run-tests!
  "Run tests in the worktree. Infers the test command from the repo structure
   unless test-cmd is supplied explicitly.

   Bounded by :timeout-ms (default `default-test-timeout-ms`). On timeout
   the test process and its children are destroyed forcibly and a failed
   result is returned whose :output contains `timeout-message-fragment` so
   leave-verify routes it as a non-actionable verify failure rather than
   redirecting back to implement.

   When the calling thread is interrupted the test process tree is
   destroyed too, the interrupt flag is restored, and a failed result
   carrying `:interrupted? true` is returned.

   After the process exits, its output readers get `output-settle-ms`
   between them. Every wait ends by :deadline-ms, the run's deadline in
   epoch milliseconds, when given: the wait for the tests too, since
   time spent inferring the command and starting the process comes out
   of a TIMEOUT-MS computed before them. When the deadline cuts that wait
   below the timeout and ends it, the tests are stopped as on a timeout,
   and the result is a `:deadline-passed?` one
   (`:verify/deadline-passed-running`), not the timeout's.

   Output past the subprocess capture limit on either stream stops the
   process tree, and the run fails with the start of the output
   (`exited-test-result`), a failure implement can act on.

   Returns parsed test results map."
  [worktree-path & {:keys [test-cmd timeout-ms deadline-ms]}]
  (let [cmd        (or test-cmd (infer-test-command worktree-path))
        timeout-ms (or timeout-ms default-test-timeout-ms)]
    (try
      ;; process/process gives us a Process handle so we can apply our own
      ;; deadline; process/shell only returns after the child exits and
      ;; would block here indefinitely on a hung test command.
      (let [proc     (process/process
                      {:dir (str worktree-path) :continue true}
                      "sh" "-c" cmd)
            stop!    (partial destroy-process-tree! (:proc proc))
            drains   [(subprocess/drain-stream (:out proc) {:on-overflow stop!})
                      (subprocess/drain-stream (:err proc) {:on-overflow stop!})]
            done-fut (future @proc)
            wait-ms  (wait-before-deadline-ms timeout-ms deadline-ms)]
        ;; Plain `try`: this component has no slingshot dependency
        ;; (rule 211 exemption a).
        (try
          (if (not= ::timeout (deref done-fut wait-ms ::timeout))
            (let [exit      (:exit @done-fut 1)
                  settle-ms (wait-before-deadline-ms output-settle-ms deadline-ms)
                  settled?  (drains-settled? drains settle-ms)]
              (run! subprocess/cancel-drain! drains)
              (exited-test-result cmd exit drains {:settled? settled? :settle-ms settle-ms}))
            (do
              ;; .destroyForcibly on the `sh` parent does NOT reliably kill the
              ;; test runner child (the actual JVM running `bb test`). Walk the
              ;; descendant tree first so children die before the shell does;
              ;; this is what produced the orphan polylith poly-cli process
              ;; observed on 2026-05-18.
              (destroy-process-tree! (:proc proc))
              (run! subprocess/cancel-drain! drains)
              ;; Bounded wait for the process future; if it does not settle,
              ;; cancel it so the thread doesn't leak across verify runs.
              (when (= ::timeout (deref done-fut (wait-before-deadline-ms 5000 deadline-ms) ::timeout))
                (future-cancel done-fut))
              (if (< wait-ms timeout-ms)
                (assoc (test-error-result (messages/t :verify/deadline-passed-running {:test-cmd cmd}))
                       :deadline-passed? true)
                (assoc (test-error-result
                        (messages/t :verify/timed-out
                                    {:timeout-ms timeout-ms :test-cmd cmd}))
                       :timed-out? true))))
          (catch InterruptedException _
            ;; The phase thread was interrupted mid-run. Kill the test
            ;; process tree (it would keep running against the worktree),
            ;; release the waiting future, then restore the interrupt flag
            ;; the exception cleared so the caller still sees it.
            (destroy-process-tree! (:proc proc))
            (run! subprocess/cancel-drain! drains)
            (future-cancel done-fut)
            (.interrupt (Thread/currentThread))
            (assoc (test-error-result
                    (messages/t :verify/interrupted {:test-cmd cmd}))
                   :interrupted? true))))
      (catch Exception e
        (test-error-result (.getMessage e))))))

(defn ^{:stratum 1} with-test-run-slot
  "Call RUN-TESTS holding one of SLOTS' permits and return its result.
   Every task of a DAG run shares the run's SLOTS (`execute-dag-loop`).
   Without SLOTS, RUN-TESTS runs directly. The wait lasts at most
   TIME-LEFT-MS, the time left before the run's deadline, or nil for none
   (N11 §2.2). A wait that the deadline or an interrupt ends runs no tests,
   and returns a `:deadline-passed?` or an `:interrupted?` result, as
   `run-tests!` does for an interrupt."
  [slots time-left-ms run-tests]
  (if (nil? slots)
    (run-tests)
    (case (acquire-test-run-slot! slots time-left-ms)
      :acquired        (run-holding-slot slots run-tests)
      :deadline-passed (assoc (test-error-result (messages/t :verify/deadline-passed-waiting))
                              :deadline-passed? true)
      :interrupted     (assoc (test-error-result (messages/t :verify/interrupted-waiting))
                              :interrupted? true))))

(defn- ^{:stratum 1} unless-run-ended
  "RUN-TESTS's result for a timeout of TIMEOUT-MS, cut to the time left
   before the run's deadline as the tests start. A failure that runs no
   tests when the run in CTX was cancelled, or reached its deadline,
   before they start, as when either lands while verify waits for a
   test-run slot. In a capsule, tests cut to the run's deadline get TERM
   from the supervisor at that deadline and KILL
   `env-deadline/stop-grace-seconds` later, so tests that ignore TERM run
   until then. The call can return later still: dag-executor's
   `env-deadline/host-grace-ms` says by how much."
  [ctx timeout-ms run-tests]
  (let [time-left (run-control/time-left-ms ctx)]
    (cond
      (run-control/run-stopped? ctx) (test-error-result (messages/t :verify/run-stopped))
      (some-> time-left (<= 0)) (assoc (test-error-result (messages/t :verify/deadline-passed))
                                       :deadline-passed? true)
      :else (run-tests (bounded-test-timeout timeout-ms time-left)))))

(defn ^{:stratum 1} run-tests-in-capsule!
  "Run tests inside a task capsule via execute-fn (N11 §6).
   Routes the test command through the executor instead of host process/shell.
   execute-fn is dag-exec/execute! passed through context to avoid cross-component requires.

   Bounded by :timeout-ms (default `default-test-timeout-ms`) — passed
   through to the capsule executor's `execute!` protocol which honours
   the option per `dag-executor.protocols.executor/TaskExecutor`. Without
   this bound a stuck `bb test` inside the capsule produced the same
   silent verify hang seen on the host path."
  [execute-fn executor env-id worktree-path & {:keys [test-cmd timeout-ms]}]
  (let [cmd        (or test-cmd "bb test")
        timeout-ms (or timeout-ms default-test-timeout-ms)]
    (try
      (let [result (execute-fn executor env-id cmd
                               {:workdir worktree-path
                                :timeout-ms timeout-ms})
            data   (:data result)
            exit   (get data :exit-code 1)
            parsed (parse-test-output (str (get data :stdout "") "\n" (get data :stderr ""))
                                      exit)]
        ;; Executors signal timeout via :timed-out? (or a sentinel exit) on
        ;; the result. Surface it on the parsed map so leave-verify routes
        ;; through the non-actionable path and doesn't redirect to implement.
        ;; A run stopped early has no summary: that is not a parse error, and
        ;; leave-verify reads no time-out from a result marked as one.
        (if (or (:timed-out? result)
                (:timed-out? data))
          (assoc (dissoc parsed :parse-error?)
                 :passed? false
                 :timed-out? true
                 :output (messages/t :verify/timed-out
                                     {:timeout-ms timeout-ms :test-cmd cmd}))
          parsed))
      (catch Exception e
        (test-error-result (.getMessage e))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} enter-verify
  "Execute verification phase.

   Runs the test suite directly inside the executor environment.
   No tester agent — the implementer already wrote test files.
   Fails fast if no execution environment is present in context."
  [ctx]
  (let [config (phase/merge-with-defaults (get-in ctx [:phase-config]))
        {:keys [gates budget]} config
        start-time (System/currentTimeMillis)

        ;; Only the milestone: the workflow runner publishes :workflow/phase-started.
        _ (phase/emit-milestone-started! ctx :verify)

        ;; Fail fast if no executor environment has been acquired
        _ (require-environment! ctx)

        worktree-path (workspace/resolve-execution-workdir ctx "verify")

        ;; Allow spec to override the test command; otherwise infer from repo structure
        test-cmd (or (get-in ctx [:execution/input :spec/test-command])
                     (get-in ctx [:execution/input :test-command]))

        ;; Wall-clock deadline for the test process. Spec wins, then
        ;; phase-config, then a phase-level default. Without this bound
        ;; a hung `bb test` (Docker acquire, stdin block, infinite loop)
        ;; freezes the verify phase indefinitely with zero events —
        ;; observed 2026-05-18 on workflow aadac7ce.
        ;; A run's deadline cuts it further as the tests start (`unless-run-ended`).
        timeout-ms (or (get-in ctx [:execution/input :spec/test-timeout-ms])
                       (get-in ctx [:execution/input :test-timeout-ms])
                       (get config :timeout-ms)
                       default-test-timeout-ms)

        ;; Run the test suite — inside capsule for governed mode, on host
        ;; otherwise. Each partial ends at :timeout-ms, so `run-tests` takes
        ;; the timeout `unless-run-ended` computes as the tests start.
        execute-fn (get ctx :execution/execute-fn)
        run-tests (if (and (= :governed (get ctx :execution/mode))
                           execute-fn
                           (get ctx :execution/executor))
                    (partial run-tests-in-capsule! execute-fn
                             (get ctx :execution/executor)
                             (get ctx :execution/environment-id)
                             worktree-path
                             :test-cmd test-cmd
                             :timeout-ms)
                    ;; The command is inferred here, before the slot wait and
                    ;; `unless-run-ended`'s deadline check, so a deadline that
                    ;; passes while it is inferred starts no tests.
                    (partial run-tests! worktree-path
                             :test-cmd (or test-cmd (infer-test-command worktree-path))
                             :deadline-ms (run-control/run-deadline-ms ctx)
                             :timeout-ms))
        slots (get-in ctx [:execution/opts :dag/test-run-slots])
        start-tests (if slots (partial after-slot-wait ctx (clock/now-ms) run-tests) run-tests)
        test-results (with-test-run-slot slots
                       (run-control/time-left-ms ctx)
                       (partial unless-run-ended ctx timeout-ms start-tests))

        ;; Phase result carries environment reference and test metrics (N6 environment model).
        ;; No serialized code — changes live in the environment's worktree.
        ;; :metrics carries pass/fail counts and test-output for the evidence bundle.
        env-id     (get ctx :execution/environment-id)
        passed?    (:passed? test-results)
        pass-count (get test-results :pass-count 0)
        raw-fails  (get test-results :fail-count 0)
        raw-errors (get test-results :error-count 0)
        ;; An uncounted error is the failed run, not a test: :tests-pass shows the summary.
        fail-count (if (:uncounted-error? test-results) 0 (+ raw-fails raw-errors))
        metrics    (cond-> (phase/test-metrics pass-count
                                               fail-count
                                               (get test-results :output ""))
                     ;; Packages that passed without a count of their tests.
                     (:package-count test-results)
                     (assoc :package-count (:package-count test-results))
                     (:parse-error? test-results)
                     (assoc :parse-error? true)
                     (:output-limit? test-results)
                     (assoc :output-limit? true)
                     (:output-unsettled? test-results)
                     (assoc :output-unsettled? true)
                     ;; The runner's own "nothing to test" claim; :tests-pass
                     ;; tells it apart from a run that counted no tests.
                     (:no-tests? test-results)
                     (assoc :no-tests? true)
                     ;; Implement reported the task already done; a claim
                     ;; needs a test that ran.
                     (contains? already-done-statuses
                                (get-in ctx [:execution/phase-results :implement :result :status]))
                     (assoc :already-done-claim? true)
                     ;; The summary quotes the run's compile errors, which can
                     ;; hold any text; a timed-out run's summary never does.
                     (and (seq (:compile-errors test-results))
                          (not (:timed-out? test-results)))
                     (assoc :compile-errors? true)
                     ;; So does its list of workspace errors.
                     (and (seq (:workspace-errors test-results))
                          (not (:timed-out? test-results)))
                     (assoc :workspace-errors? true)
                     (seq (:failures test-results))
                     (assoc :failures (:failures test-results)))
        summary    (if passed?
                     (output/verify-passed-message test-results)
                     (output/verify-failure-message test-results raw-fails raw-errors))
        result     (verify-result env-id passed? summary metrics)]

    (phase/enter-context ctx :verify nil gates budget start-time result)))

(registration/register! ::verify default-config
                        (registration/callbacks #'enter-verify #'leave-verify #'error-verify))

(comment
  (phase/get-phase-interceptor {:phase :verify})
  (phase/phase-defaults :verify))
