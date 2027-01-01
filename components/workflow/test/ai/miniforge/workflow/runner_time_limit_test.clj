;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-time-limit-test
  "A governed run's wall-clock limit (N11 §2.2): the runner computes it
   before acquisition, gives it to the capsule, and fails the run with a
   :timeout anomaly once the deadline passes. A local run has no limit."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag-exec]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.boundary.environment-ownership :as ownership]
   [ai.miniforge.workflow.checkpoint-store-records :as checkpoint-records]
   [ai.miniforge.workflow.checkpoint-test-support :as checkpoint-test-support]
   [ai.miniforge.workflow.context :as ctx]
   [ai.miniforge.workflow.environment-records :as records]
   [ai.miniforge.workflow.governed-environment :as governed]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.phase-test-support :as phase-test-support]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-checkpoint :as runner-checkpoint]
   [ai.miniforge.workflow.runner-defaults :as defaults]
   [ai.miniforge.workflow.runner-environment :as environment]
   [ai.miniforge.workflow.runner-execution-boundary :as execution-boundary]
   [ai.miniforge.workflow.runner-loop :as pipeline-loop]
   [ai.miniforge.workflow.runner-outcome :as outcome]
   [ai.miniforge.workflow.runner-phase-step :as phase-step]
   [ai.miniforge.workflow.runner-preparation :as preparation]
   [ai.miniforge.workflow.runner-time-limit :as time-limit]
   [ai.miniforge.workflow.stop-signal :as stop-signal]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [slingshot.slingshot :refer [throw+ try+]]))

(use-fixtures :each
  phase-test-support/with-workflow-phase-test-support
  checkpoint-test-support/with-temp-checkpoint-root)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the fixed test clock reads when a run starts."
  1000000)

(def ^{:stratum 0} ^:private configured-limit-seconds
  "A workflow's own :max-total-time-seconds: any value other than the
   runner default, so a test can tell which one applied."
  90)

(def ^{:stratum 0} ^:private limit-seconds
  "The limit of `run-limit`, in seconds."
  60)

(defn- ^{:stratum 0} test-context
  "A context for one phase, with LIMIT as its time limit when given."
  [limit]
  (cond-> (ctx/create-context {:workflow/id :test
                               :workflow/version "1.0.0"
                               :workflow/pipeline [{:phase phase-test-support/runner-test-done}]}
                              {:task "Test"}
                              {})
    limit (assoc :execution/time-limit limit)))

(def ^{:stratum 0} ^:private acquired-env
  "What a stubbed acquisition returns: an environment the run must release."
  {:environment-id "env-1"})

(defn- ^{:stratum 0} live-control-state []
  (atom {:paused false :stopped false :adjustments {}}))

(defn- ^{:stratum 0} timeout-error [result]
  (some #(when (= :pipeline-timeout (:type %)) %) (:execution/errors result)))

(defn- ^{:stratum 0} worktree-env-config
  "The env-config a local acquisition given OPTS records for its worktree."
  [opts]
  (let [seen (atom nil)
        fns  {:create-registry (constantly :registry)
              :select-exec     (constantly ::worktree)
              :executor-type   (constantly :worktree)}]
    (with-redefs [environment/dag-executor-fns (constantly fns)
                  environment/build-env-record (fn [_ _ _ env-config _] (reset! seen env-config) {})]
      (environment/acquire-execution-environment! :wf (assoc opts :execution-mode :local)))
    @seen))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} loop-through-a-late-checkpoint
  "`pipeline-loop/execute-pipeline-loop` of CONTEXT, whose phase never
   ends the run, with MAX-PHASES and MAX-RETRIES as its guards. Each
   checkpoint write ends at CONTEXT's deadline, and stops the run as well
   when STOP? is set."
  [context max-phases max-retries stop?]
  (let [now     (atom start-ms)
        control (live-control-state)]
    (with-redefs [clock/now-ms (fn [] @now)
                  defaults/max-consecutive-phase-retries (constantly max-retries)
                  phase-step/execute-phase (fn [_ context _ _] context)
                  runner-checkpoint/checkpoint! (fn [_]
                                                  (when stop? (swap! control assoc :stopped true))
                                                  (reset! now (get-in context [:execution/time-limit :deadline-ms])))]
      (pipeline-loop/execute-pipeline-loop [{:phase phase-test-support/runner-test-done}]
                                           context {} control max-phases))))

(def ^{:stratum 1} ^:private configured-limit-ms (* 1000 configured-limit-seconds))

(def ^{:stratum 1} ^:private configured-workflow
  {:workflow/id :test
   :workflow/config {:max-total-time-seconds configured-limit-seconds}})

(def ^{:stratum 1} ^:private run-limit
  "A run's :run-time-limit, `limit-seconds` from `start-ms`."
  {:time-limit-ms (* 1000 limit-seconds) :deadline-ms (+ start-ms (* 1000 limit-seconds))})

(defn- ^{:stratum 1} iterate-once
  "One `runner/execute-single-iteration` of CONTEXT under CONTROL-STATE
   (a live one by default). Its checkpoint write is stubbed: these tests
   are about the deadline, and a durable write would make them slow."
  ([context] (iterate-once context (live-control-state)))
  ([context control-state]
   (with-redefs [runner-checkpoint/checkpoint! (constantly nil)]
     (runner/execute-single-iteration [] context {} control-state))))

(defn- ^{:stratum 1} capture-acquisition
  "Run `preparation/acquire-environment` for WORKFLOW with OPTS, the clock
   at `start-ms` and acquisition stubbed. Returns
   [env-opts-acquisition-saw opts']."
  [workflow opts]
  (let [seen (atom nil)]
    (with-redefs [clock/now-ms (constantly start-ms)
                  environment/acquire-execution-environment! (fn [_ env-opts] (reset! seen env-opts) nil)]
      (let [[_ opts'] (preparation/acquire-environment workflow {} opts)]
        [@seen opts']))))

(defn- ^{:stratum 1} acquire-returning-at
  "Run `preparation/acquire-environment` of WORKFLOW, governed, with an
   acquisition that returns `acquired-env` once the clock reads
   RETURNED-AT, and the start check recorded. Returns
   [acquired opts' start-checked?]."
  [workflow returned-at]
  (let [now (atom start-ms)
        checked (atom false)]
    (with-redefs [clock/now-ms (fn [] @now)
                  environment/acquire-execution-environment! (fn [_ _] (reset! now returned-at) acquired-env)
                  environment/require-start! (fn [_ _ env] (reset! checked true) env)]
      (conj (preparation/acquire-environment workflow {} {:execution-mode :governed}) @checked))))

(defn- ^{:stratum 1} acquire-failing-at
  "Run `preparation/acquire-environment` of WORKFLOW, governed, with an
   acquisition that fails once the clock reads FAILED-AT. Returns
   [acquired opts'], or the anomaly it throws."
  [workflow failed-at]
  (let [now (atom start-ms)]
    (with-redefs [clock/now-ms (fn [] @now)
                  environment/acquire-execution-environment!
                  (fn [_ _]
                    (reset! now failed-at)
                    (throw+ {:anomaly/category :anomalies.executor/acquisition-failed}))]
      (try+ (preparation/acquire-environment workflow {} {:execution-mode :governed})
            (catch map? thrown thrown)))))

(deftest ^{:stratum 1} test-the-longest-limit-is-the-latest-deadline-a-long-holds
  (let [longest (time-limit/longest-limit-seconds start-ms)]
    (testing "given the longest limit → its deadline fits in a long, and one a second later would not"
      (is (<= (+' start-ms (*' 1000 longest)) Long/MAX_VALUE))
      (is (> (+' start-ms (*' 1000 (inc longest))) Long/MAX_VALUE)))
    (testing "given the longest limit computed again 5 s later → the latest deadline a long
              holds, with no overflow"
      (is (= Long/MAX_VALUE
             (get-in (time-limit/with-run-time-limit {:workflow/id :test}
                       {:execution-mode :governed :max-time-seconds longest}
                       (+ start-ms 5000))
                     [:run-time-limit :deadline-ms]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-run-takes-its-workflow-limit-else-the-runner-default
  (testing "given a governed run whose workflow sets :max-total-time-seconds → that limit"
    (is (= {:time-limit-ms configured-limit-ms :deadline-ms (+ start-ms configured-limit-ms)}
           (:run-time-limit (time-limit/with-run-time-limit
                              configured-workflow {:execution-mode :governed} start-ms)))))
  (testing "given a governed run whose workflow sets none → the runner default, 6 hours"
    (is (= (* 6 60 60) (defaults/governed-time-limit-seconds)))
    (is (= (* 1000 (defaults/governed-time-limit-seconds))
           (get-in (time-limit/with-run-time-limit
                     {:workflow/id :test} {:execution-mode :governed} start-ms)
                   [:run-time-limit :time-limit-ms]))))
  (testing "given an earlier deadline already in opts, such as the CLI's → it is kept"
    (is (= run-limit
           (:run-time-limit (time-limit/with-run-time-limit
                              configured-workflow {:execution-mode :governed :run-time-limit run-limit}
                              start-ms)))))
  (testing "given a local run → no limit, whatever its workflow sets"
    (is (= {:execution-mode :local}
           (time-limit/with-run-time-limit configured-workflow {:execution-mode :local} start-ms)))
    (is (= {} (time-limit/with-run-time-limit configured-workflow {} start-ms)))))

(deftest ^{:stratum 2} test-a-governed-runs-max-time-takes-the-place-of-its-workflows-limit
  (testing "given :max-time-seconds (mf run --max-time) and a workflow limit → the flag's"
    (is (= {:time-limit-ms 5400000 :deadline-ms (+ start-ms 5400000)}
           (:run-time-limit (time-limit/with-run-time-limit
                              configured-workflow {:execution-mode :governed :max-time-seconds 5400} start-ms)))))
  (testing "given a 12-hour flag, its limit computed again a second later as the runner does →
            still 12 hours from the first, not the 6-hour default, and still 12 hours long"
    (let [twelve-hours (* 12 60 60)
          first-limit  (time-limit/with-run-time-limit {:workflow/id :test}
                         {:execution-mode :governed :max-time-seconds twelve-hours}
                         start-ms)]
      (is (= {:time-limit-ms (* 1000 twelve-hours) :deadline-ms (+ start-ms (* 1000 twelve-hours))}
             (:run-time-limit (time-limit/with-run-time-limit {:workflow/id :test} first-limit
                                (+ start-ms 1000)))))))
  (testing "given a local run → the flag sets no limit"
    (is (not (contains? (time-limit/with-run-time-limit
                          configured-workflow {:execution-mode :local :max-time-seconds 5400} start-ms)
                        :run-time-limit))))
  (testing "given a deadline already in opts and a flag that ends 30 s before it → the flag's"
    (is (= {:time-limit-ms 30000 :deadline-ms (+ start-ms 30000)}
           (:run-time-limit (time-limit/with-run-time-limit
                              {:workflow/id :test}
                              {:execution-mode :governed :max-time-seconds 30 :run-time-limit run-limit}
                              start-ms))))))

(deftest ^{:stratum 2} test-a-runs-limit-computed-again-is-the-first
  (doseq [[setup workflow opts] [["--max-time" configured-workflow {:execution-mode :governed :max-time-seconds 5400}]
                                 ["a workflow limit" configured-workflow {:execution-mode :governed}]
                                 ["neither" {:workflow/id :test} {:execution-mode :governed}]]]
    (testing (str "given " setup ", the limit computed again a second later, as the runner
                   does after the CLI → the CLI's limit")
      (let [first-opts (time-limit/with-run-time-limit workflow opts start-ms)]
        (is (some? (:run-time-limit first-opts)))
        (is (= (:run-time-limit first-opts)
               (:run-time-limit (time-limit/with-run-time-limit workflow first-opts (+ start-ms 1000)))))))))

(deftest ^{:stratum 2} test-a-run-limit-expires-at-its-deadline
  (is (false? (time-limit/expired? nil start-ms)) "no limit never expires")
  (is (false? (time-limit/expired? run-limit (dec (:deadline-ms run-limit)))))
  (is (true? (time-limit/expired? run-limit (:deadline-ms run-limit))))
  (is (= limit-seconds (time-limit/limit-seconds run-limit))))

(deftest ^{:stratum 2} test-a-governed-capsule-and-its-registry-get-the-runs-deadline
  (testing "given a governed acquisition with a deadline → the env-config the capsule
            executor receives and the registry config its runtime probes read both carry it"
    (let [seen     (atom nil)
          registry (atom nil)
          fns      {:create-registry (fn [config] (reset! registry config) :registry)
                    :select-exec     (constantly ::capsule)
                    :executor-type   (constantly :docker)}]
      (with-redefs [environment/dag-executor-fns (constantly fns)
                    governed/acquire! (fn [_ _ _ env-config _] (reset! seen env-config) {:executor ::capsule})]
        (environment/acquire-execution-environment! :wf {:execution-mode :governed
                                                         :deadline-ms    (+ start-ms configured-limit-ms)}))
      (is (= (+ start-ms configured-limit-ms) (:deadline-ms @seen)))
      (is (= (+ start-ms configured-limit-ms) (get-in @registry [:docker :deadline-ms])))))
  (testing "given a registry with a Kubernetes slot → that slot gets the deadline too"
    (is (= {:kubernetes {:namespace "n" :deadline-ms 5} :docker {:image "i" :deadline-ms 5}}
           (environment/with-probe-deadline {:kubernetes {:namespace "n"} :docker {:image "i"}} 5))))
  (testing "given a local run's registry → unchanged: it has no capsule slot to give it"
    (is (= {:worktree {}} (environment/with-probe-deadline {:worktree {}} 5))))
  (testing "given no deadline → the config is unchanged"
    (is (= {:docker {:image "i"}} (environment/with-probe-deadline {:docker {:image "i"}} nil)))))

(deftest ^{:stratum 2} test-the-initial-context-carries-the-run-limit
  (let [built (preparation/build-initial-context
               {:workflow/id :t :workflow/version "1.0.0" :workflow/pipeline [{:phase :done}]}
               {:task "x"}
               {:execution-mode :governed :environment-id "env-1"
                :executor (reify dag-exec/TaskExecutor (executor-type [_] :docker))
                :worktree-path "/host/worktrees/task-1" :capsule-workdir "/workspace"
                :run-time-limit run-limit}
               (constantly nil))]
    (is (= run-limit (:execution/time-limit built)))))

(deftest ^{:stratum 2} test-a-passed-deadline-starts-no-phase
  (let [ran (atom false)]
    (with-redefs [clock/now-ms (constantly (:deadline-ms run-limit))
                  phase-step/execute-phase (fn [_ context _ _] (reset! ran true) context)]
      (let [result (iterate-once (test-context run-limit))
            error  (timeout-error result)]
        (is (false? @ran))
        (is (= :failed (:execution/status result)))
        (is (= (messages/t :status/pipeline-timeout {:seconds limit-seconds}) (:message error)))
        (is (= :timeout (get-in error [:anomaly :anomaly/type])))
        (is (= (:time-limit-ms run-limit) (get-in error [:anomaly :anomaly/data :time-limit-ms])))))))

(deftest ^{:stratum 2} test-a-deadline-passed-during-the-phase-fails-the-run
  (testing "given the deadline passes during a phase → its LLM calls see it, and the run fails after the phase"
    (let [now  (atom start-ms)
          seen (atom [])]
      (with-redefs [clock/now-ms (fn [] @now)
                    llm/call-with-cancel-signal (fn [cancelled? f]
                                                  (swap! seen conj (cancelled?))
                                                  (let [result (f)]
                                                    (swap! seen conj (cancelled?))
                                                    result))
                    phase-step/execute-phase (fn [_ context _ _]
                                               (reset! now (:deadline-ms run-limit))
                                               context)]
        (let [result (iterate-once (test-context run-limit))]
          (is (= [false true] @seen) "false before the deadline, true once it passes")
          (is (= :failed (:execution/status result)))
          (is (some? (timeout-error result))))))))

(deftest ^{:stratum 2} test-a-deadline-passed-in-a-checkpoint-write-is-the-runs-timeout
  (let [context (assoc (test-context run-limit) :execution/current-phase phase-test-support/runner-test-done)]
    (doseq [[guard max-phases max-retries] [["phase count" 1 3] ["retry count" 50 1]]]
      (testing (str "given a deadline passed in the checkpoint write that spends the " guard
                    " → the run fails with its timeout, not the guard's failure")
        (let [result (loop-through-a-late-checkpoint context max-phases max-retries false)]
          (is (= :failed (:execution/status result)))
          (is (some? (timeout-error result)))
          (is (not-any? #(#{:max-phases-exceeded :phase-retries-exhausted} (:type %))
                        (:execution/errors result)))))
      (testing (str "given a stop as well, with the " guard " spent → the stop wins")
        (let [result (loop-through-a-late-checkpoint context max-phases max-retries true)]
          (is (= :cancelled (:execution/status result)))
          (is (nil? (timeout-error result))))))))

(deftest ^{:stratum 2} test-a-run-completed-at-the-deadline-stays-completed
  (doseq [status [:completed :completed-with-warnings]]
    (testing (str "given a run whose last phase ends " status " as the deadline passes → it stays " status)
      (let [now (atom start-ms)]
        (with-redefs [clock/now-ms (fn [] @now)
                      phase-step/execute-phase (fn [_ context _ _]
                                                 (reset! now (:deadline-ms run-limit))
                                                 (assoc context :execution/status status))]
          (let [result (iterate-once (test-context run-limit))]
            (is (= status (:execution/status result)))
            (is (nil? (timeout-error result)))))))))

(deftest ^{:stratum 2} test-a-stop-in-a-phase-that-completes-the-run-with-warnings-is-not-recorded
  (let [now           (atom start-ms)
        control-state (live-control-state)]
    (with-redefs [clock/now-ms (fn [] @now)
                  phase-step/execute-phase (fn [_ context _ _]
                                             (swap! control-state assoc :stopped true)
                                             (reset! now (:deadline-ms run-limit))
                                             (assoc context :execution/status :completed-with-warnings))]
      (let [result (iterate-once (test-context run-limit) control-state)]
        (is (= :completed-with-warnings (:execution/status result)))
        (is (not-any? #(= :dashboard-stop (:type %)) (:execution/errors result))
            "the phase completed the run, so neither the stop nor the timeout is recorded")
        (is (nil? (timeout-error result)))))))

(deftest ^{:stratum 2} test-a-stop-wins-over-a-passed-deadline
  (with-redefs [clock/now-ms (constantly (:deadline-ms run-limit))]
    (let [result (iterate-once (test-context run-limit)
                               (atom {:paused false :stopped true :adjustments {}}))]
      (is (= :cancelled (:execution/status result)))
      (is (nil? (timeout-error result))))))

(deftest ^{:stratum 2} test-a-paused-run-times-out-without-a-phase
  (testing "given the deadline passes while the run is paused → it leaves the wait
            and fails with its timeout, and no phase starts"
    (let [now (atom start-ms)
          ran (atom false)]
      (with-redefs [clock/now-ms (fn [] (swap! now + (quot (:time-limit-ms run-limit) 2)))
                    defaults/pause-poll-interval-ms (constantly 1)
                    phase-step/execute-phase (fn [_ context _ _] (reset! ran true) context)]
        (let [result (iterate-once (test-context run-limit)
                                   (atom {:paused true :stopped false :adjustments {}}))]
          (is (false? @ran))
          (is (= :failed (:execution/status result)))
          (is (some? (timeout-error result))))))))

(deftest ^{:stratum 2} test-a-paused-runs-wait-ends-at-the-deadline-not-the-next-poll
  (testing "given a run paused with 50 ms left and a 10 s pause poll → it leaves the wait
            at the deadline and fails with its timeout"
    (let [left-ms 50
          started (clock/now-ms)
          limit   {:time-limit-ms left-ms :deadline-ms (+ started left-ms)}]
      (with-redefs [defaults/pause-poll-interval-ms (constantly 10000)]
        (let [result (iterate-once (test-context limit) (atom {:paused true :stopped false :adjustments {}}))]
          (is (< (- (clock/now-ms) started) 5000))
          (is (= :failed (:execution/status result)))
          (is (some? (timeout-error result))))))))

(deftest ^{:stratum 2} test-a-capsule-gets-the-runs-deadline
  (with-redefs [clock/now-ms (constantly (dec (:deadline-ms run-limit)))]
    (is (= (:deadline-ms run-limit) (outcome/capsule-deadline-ms run-limit))))
  (is (nil? (outcome/capsule-deadline-ms nil)) "no limit, no deadline")
  (testing "given the deadline passed → nothing launches: the run's timeout is thrown"
    (with-redefs [clock/now-ms (constantly (:deadline-ms run-limit))]
      (let [thrown (try+ (outcome/capsule-deadline-ms run-limit) (catch map? t t))]
        (is (= :anomalies.executor/timeout (:anomaly/category thrown)))
        (is (= :pipeline-timeout (:execution/error-type thrown)))))))

(deftest ^{:stratum 2} test-a-worktree-gets-the-runs-deadline-only-when-the-run-has-one
  (testing "given a local run with a deadline, as a DAG task's run inherits → its worktree's env-config carries it"
    (is (= (:deadline-ms run-limit) (:deadline-ms (worktree-env-config {:deadline-ms (:deadline-ms run-limit)})))))
  (testing "given a local run with none → the env-config has no :deadline-ms"
    (let [config (worktree-env-config {})]
      (is (some? config))
      (is (not (contains? config :deadline-ms))))))

(deftest ^{:stratum 2} test-a-local-run-has-no-deadline
  (with-redefs [clock/now-ms (constantly Long/MAX_VALUE)
                phase-step/execute-phase (fn [_ context _ _] context)]
    (let [result (iterate-once (test-context nil))]
      (is (nil? (timeout-error result)))
      (is (not= :failed (:execution/status result))))))

(deftest ^{:stratum 2} test-preparation-gives-the-capsule-the-limit
  (testing "given a governed acquisition → it passes the run's deadline, and opts' carry
            the limit computed before it"
    (let [[env-opts opts'] (capture-acquisition configured-workflow {:execution-mode :governed})]
      (is (= (+ start-ms configured-limit-ms) (:deadline-ms env-opts)))
      (is (= {:time-limit-ms configured-limit-ms :deadline-ms (+ start-ms configured-limit-ms)}
             (:run-time-limit opts')))))
  (testing "given a pre-acquired governed capsule → the run is still bounded"
    (let [capsule (reify dag-exec/TaskExecutor (executor-type [_] :docker))
          [env-opts opts'] (capture-acquisition configured-workflow
                                                {:execution-mode :governed
                                                 :executor capsule :environment-id "env-1"})]
      (is (nil? env-opts) "nothing is acquired")
      (is (= configured-limit-ms (get-in opts' [:run-time-limit :time-limit-ms])))))
  (testing "given a local acquisition → no limit is asked for"
    (let [[env-opts opts'] (capture-acquisition configured-workflow {:execution-mode :local})]
      (is (some? env-opts))
      (is (nil? (:deadline-ms env-opts)))
      (is (not (contains? opts' :run-time-limit))))))

(deftest ^{:stratum 2} test-expiry-during-acquisition-is-the-runs-timeout
  (testing "given a failure after the deadline → nothing is acquired, and the run's
            timeout is given as data"
    (let [[acquired opts'] (acquire-failing-at configured-workflow (+ start-ms configured-limit-ms))
          timeout          (:execution/timed-out-before-start opts')]
      (is (nil? acquired))
      (is (= :anomalies.executor/timeout (:anomaly/category timeout)))
      (is (= :pipeline-timeout (:execution/error-type timeout)))
      (is (= :anomalies.executor/acquisition-failed (:timeout/cause timeout)))))
  (testing "given a failure before the deadline → the acquisition failure"
    (is (= :anomalies.executor/acquisition-failed
           (:anomaly/category (acquire-failing-at configured-workflow (inc start-ms))))))
  (testing "given an environment returned after the deadline → it is returned for release
            and merged into opts', which carry the run's timeout, and its start is not checked"
    (let [[acquired opts' checked?] (acquire-returning-at configured-workflow (+ start-ms configured-limit-ms))
          timeout                   (:execution/timed-out-before-start opts')]
      (is (= acquired-env acquired))
      (is (= "env-1" (:environment-id opts')))
      (is (= :pipeline-timeout (:execution/error-type timeout)))
      (is (not (contains? timeout :timeout/cause)))
      (is (false? checked?))))
  (testing "given an environment returned before the deadline → no timeout, and its start
            is checked"
    (let [[acquired opts' checked?] (acquire-returning-at configured-workflow (inc start-ms))]
      (is (= acquired-env acquired))
      (is (not (contains? opts' :execution/timed-out-before-start)))
      (is (true? checked?))))
  (testing "given a run that acquires nothing, past its deadline → opts' carry the run's timeout"
    (with-redefs [clock/now-ms (constantly (:deadline-ms run-limit))]
      (let [[acquired opts'] (preparation/acquire-environment configured-workflow {}
                                                              {:skip-environment? true :run-time-limit run-limit})]
        (is (nil? acquired))
        (is (= :pipeline-timeout (get-in opts' [:execution/timed-out-before-start :execution/error-type]))))))
  (testing "given a run that acquires nothing, before its deadline → no timeout"
    (with-redefs [clock/now-ms (constantly (dec (:deadline-ms run-limit)))]
      (is (not (contains? (second (preparation/acquire-environment configured-workflow {}
                                                                   {:skip-environment? true :run-time-limit run-limit}))
                          :execution/timed-out-before-start))))))

(deftest ^{:stratum 2} test-a-governed-runs-host-worktree-gets-the-deadline-too
  (testing "given a governed acquisition, which provisions the host worktree first → its
            executor gets the same deadline as the capsule's"
    (let [built (atom [])]
      (with-redefs [records/build (fn [executor _ _ config _]
                                    (swap! built conj [executor (:deadline-ms config)])
                                    {:environment-id (str executor)})
                    ownership/transfer! (fn [_ _ f] (f))]
        (governed/acquire! ::capsule :wf :governed {:deadline-ms (:deadline-ms run-limit)}
                           {:create-registry (constantly :registry) :select-exec (constantly ::worktree)}))
      (is (= [[::worktree (:deadline-ms run-limit)] [::capsule (:deadline-ms run-limit)]] @built)))))

(deftest ^{:stratum 2} test-a-retry-backoff-ends-at-the-deadline
  (let [retry  (assoc (test-context run-limit)
                      :execution/current-phase :implement
                      :execution/phase-results {:implement {:status :retrying}}
                      :phase {:iterations 3})
        waited (fn [context now]
                 (let [ms (atom nil)]
                   (with-redefs [clock/now-ms (constantly now)
                                 stop-signal/sleep! (fn [_ wait-ms] (reset! ms wait-ms) false)]
                     (#'phase-step/apply-backoff-if-retrying! context (live-control-state)))
                   @ms))]
    (is (= 500 (waited retry (- (:deadline-ms run-limit) 500)))
        "the 4 s backoff of a third attempt is cut to the 500 ms left")
    (is (= 0 (waited retry (:deadline-ms run-limit))) "none once the deadline has passed")
    (is (= 4000 (waited (dissoc retry :execution/time-limit) start-ms)) "a run with no limit waits it all")))

(deftest ^{:stratum 2} test-a-checkpoint-records-the-runs-limit
  (let [workflow (:execution/workflow (test-context nil))
        snapshot (checkpoint-records/build-machine-snapshot
                  (assoc (test-context run-limit) :execution/mode :local))
        resumed  (fn [opts] (preparation/build-initial-context
                             workflow {:task "x"}
                             (merge {:resume-machine-snapshot snapshot :resume-phase-results {}} opts)
                             (constantly nil)))]
    (is (= run-limit (:execution/time-limit snapshot)))
    (testing "given a resume → it runs under the limit its own opts give it, not the checkpoint's"
      (let [unlimited (resumed {})
            inherited (resumed {:run-time-limit {:time-limit-ms configured-limit-ms :deadline-ms 5000000}})]
        (is (= (:execution/id snapshot) (:execution/id unlimited) (:execution/id inherited))
            "both are the resumed run")
        (is (nil? (:execution/time-limit unlimited)) "a local resume with no limit has none")
        (is (= configured-limit-ms (get-in inherited [:execution/time-limit :time-limit-ms])))))))

(deftest ^{:stratum 2} test-a-throw-after-the-deadline-is-the-runs-timeout
  (let [crash (fn [now control-state throwable]
                (with-redefs [clock/now-ms (constantly now)
                              pipeline-loop/execute-pipeline-loop (fn [& _] (throw throwable))]
                  (execution-boundary/execute-with-exception-handling
                   [] (test-context run-limit) {} control-state 10 (volatile! nil))))
        past   (inc (:deadline-ms run-limit))
        thrown (ex-info "on-phase-complete failed" {})]
    (testing "given a throw past the deadline → the run's timeout, the exception kept as its cause"
      (let [r (crash past (live-control-state) thrown)]
        (is (= :failed (:execution/status r)))
        (is (= [:pipeline-exception :pipeline-timeout] (mapv :type (:execution/errors r))))
        (is (= :pipeline-exception (get-in (timeout-error r) [:data :timeout/cause])))
        (is (= :anomalies.executor/timeout (response/last-anomaly (:execution/response-chain r))))))
    (testing "given a throw before the deadline → the exception, as before"
      (is (= [:pipeline-exception]
             (mapv :type (:execution/errors (crash start-ms (live-control-state) thrown))))))
    (testing "given a stopped run → not turned into a timeout"
      (is (= [:pipeline-exception]
             (mapv :type (:execution/errors (crash past (atom {:stopped true}) thrown))))))
    (testing "given a fatal error past the deadline → it still propagates"
      (is (thrown? OutOfMemoryError (crash past (live-control-state) (OutOfMemoryError. "test")))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.runner-time-limit-test))
