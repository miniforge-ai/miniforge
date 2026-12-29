;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.run-deadline-inheritance-test
  "Runs that a governed run starts inherit its deadline (N11 §2.2). A DAG
   task's run, and any capsule it acquires, stop no later than the parent
   run, and the DAG loop starts no batch after the deadline."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [ai.miniforge.workflow.dag-sub-workflow :as sub-workflow]
   [ai.miniforge.workflow.runner-defaults :as runner-defaults]
   [ai.miniforge.workflow.runner-environment :as environment]
   [ai.miniforge.workflow.runner-preparation :as preparation]
   [ai.miniforge.workflow.runner-time-limit :as time-limit]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private parent-start-ms
  "The epoch millisecond the parent run started."
  1000000)

(def ^{:stratum 0} ^:private child-start-ms
  "When the child run starts: 10 s into the parent's 30 s."
  1010000)

(def ^{:stratum 0} ^:private parent-limit
  "The parent's :run-time-limit: 30 s from `parent-start-ms`."
  {:time-limit-ms 30000 :deadline-ms 1030000})

(def ^{:stratum 0} ^:private long-parent-limit
  "A parent's :run-time-limit of 12 hours from `parent-start-ms`, as
   `mf run --max-time 12h` gives it: later than 6 hours from
   `child-start-ms`."
  {:time-limit-ms 43200000 :deadline-ms 44200000})

(def ^{:stratum 0} ^:private child-workflow
  "A task workflow whose own limit, one hour, is longer than the time the
   parent has left."
  {:workflow/id :child :workflow/config {:max-total-time-seconds 3600}})

(def ^{:stratum 0} ^:private child-own-workflow
  "A child workflow whose own limit, 5 s, ends before the 20 s the parent
   has left at `child-start-ms`."
  {:workflow/config {:max-total-time-seconds 5}})

(def ^{:stratum 0} ^:private child-own-limit-ms
  "`child-own-workflow`'s limit in milliseconds."
  5000)

(def ^{:stratum 0} ^:private late-start-ms
  "How long after the parent's deadline the late child starts."
  5000)

(def ^{:stratum 0} ^:private root-id (random-uuid))

(def ^{:stratum 0} ^:private left-id (random-uuid))

(defn- ^{:stratum 0} plan-task [id deps]
  {:task/id id :task/description (str id) :task/type :implement :task/dependencies deps})

(defn- ^{:stratum 0} rate-limited
  "TASK-DEF's result when a provider rate-limits it until RESET."
  [task-def reset]
  (dag/err :task-execution-failed (str "429 Too Many Requests: rate limit, resets in " reset)
           {:task-id (:task/id task-def)
            :metrics {:tokens 100 :cost-usd 0.5 :duration-ms 1}}))

(defn- ^{:stratum 0} logged?
  [entries event]
  (boolean (some #(= event (:log/event %)) @entries)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private chain-plan
  "left depends on root, so it would start in a second batch."
  {:plan/id (random-uuid)
   :plan/name "chain"
   :plan/tasks [(plan-task root-id []) (plan-task left-id [root-id])]})

(defn- ^{:stratum 1} capture-child-acquisition
  "Prepare a child run of `child-workflow` with OPTS at `child-start-ms`,
   acquisition stubbed. Returns [env-opts-acquisition-saw opts']."
  [opts]
  (let [seen (atom nil)]
    (with-redefs [clock/now-ms (constantly child-start-ms)
                  environment/acquire-execution-environment! (fn [_ env-opts] (reset! seen env-opts) nil)]
      (let [[_ opts'] (preparation/acquire-environment child-workflow {} opts)]
        [@seen opts']))))

(deftest ^{:stratum 1} test-a-child-keeps-the-parents-earlier-deadline
  (let [time-left (- (:deadline-ms parent-limit) child-start-ms)]
    (testing "given a governed child → it gets the parent's deadline and the time left"
      (is (= {:time-limit-ms time-left :deadline-ms (:deadline-ms parent-limit)}
             (:run-time-limit (time-limit/with-run-time-limit
                                child-workflow {:execution-mode :governed :run-time-limit parent-limit}
                                child-start-ms)))))
    (testing "given a local child → it inherits the deadline too"
      (is (= {:time-limit-ms time-left :deadline-ms (:deadline-ms parent-limit)}
             (:run-time-limit (time-limit/with-run-time-limit
                                child-workflow {:run-time-limit parent-limit} child-start-ms)))))
    (testing "given a child limit that ends first → the child's own limit wins"
      (is (= {:time-limit-ms child-own-limit-ms :deadline-ms (+ child-start-ms child-own-limit-ms)}
             (:run-time-limit (time-limit/with-run-time-limit
                                child-own-workflow
                                {:execution-mode :governed :run-time-limit parent-limit}
                                child-start-ms)))))
    (testing "given a child started after the deadline → it has no time left"
      (is (= (- late-start-ms) (get-in (time-limit/with-run-time-limit
                                         child-workflow {:run-time-limit parent-limit}
                                         (+ (:deadline-ms parent-limit) late-start-ms))
                                       [:run-time-limit :time-limit-ms]))))))

(deftest ^{:stratum 1} test-a-child-with-no-limit-of-its-own-takes-the-parents-deadline
  (testing "given a governed child whose workflow sets no limit, under a parent deadline more
            than 6 hours away → the parent's deadline, not 6 hours from the child's start"
    (is (= {:time-limit-ms (- (:deadline-ms long-parent-limit) child-start-ms)
            :deadline-ms   (:deadline-ms long-parent-limit)}
           (:run-time-limit (time-limit/with-run-time-limit
                              {:workflow/id :child}
                              {:execution-mode :governed :run-time-limit long-parent-limit}
                              child-start-ms))))))

(deftest ^{:stratum 1} test-a-dag-task-run-inherits-the-limit
  (is (= parent-limit (:run-time-limit (sub-workflow/task-sub-opts {:execution/time-limit parent-limit}))))
  (is (not (contains? (sub-workflow/task-sub-opts {}) :run-time-limit))
      "a run without a limit passes none"))

(deftest ^{:stratum 1} test-a-dag-task-run-stops-at-its-parents-deadline
  (let [parent   {:execution/workflow {:workflow/pipeline [{:phase :plan} {:phase :implement} {:phase :release}]}
                  :execution/opts {:execution-mode :governed :max-time-seconds 43200}
                  :execution/time-limit long-parent-limit}
        task-wf  (sub-workflow/task-sub-workflow {:task/id :a :task/description "a"} parent)
        task-opts (sub-workflow/task-sub-opts parent)]
    (testing "given a DAG task of a governed run → its workflow sets no limit, and the run's
              --max-time is not passed to it"
      (is (not (contains? task-wf :workflow/config)))
      (is (= :governed (:execution-mode task-opts)))
      (is (not (contains? task-opts :max-time-seconds))))
    (testing "given a parent run of 12 hours and its task's run started 10 s in → the task's
              run stops at the parent's deadline"
      (is (= {:time-limit-ms (- (:deadline-ms long-parent-limit) child-start-ms)
              :deadline-ms   (:deadline-ms long-parent-limit)}
             (:run-time-limit (time-limit/with-run-time-limit task-wf task-opts child-start-ms)))))))

(deftest ^{:stratum 1} test-a-child-launched-after-the-deadline-is-refused
  (with-redefs [clock/now-ms (constantly (:deadline-ms parent-limit))
                environment/acquire-execution-environment! (fn [_ _] (throw (ex-info "launched" {})))]
    (let [[acquired opts'] (preparation/acquire-environment child-workflow {}
                                                            {:execution-mode :governed
                                                             :run-time-limit parent-limit})]
      (is (nil? acquired) "nothing launches")
      (is (= :anomalies.executor/timeout
             (get-in opts' [:execution/timed-out-before-start :anomaly/category]))
          "the run's timeout, for the run to fail with"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-childs-capsule-stops-by-the-parents-deadline
  (let [[env-opts opts'] (capture-child-acquisition {:execution-mode :governed
                                                     :run-time-limit parent-limit})]
    (is (= (:deadline-ms parent-limit) (:deadline-ms env-opts))
        "the capsule is given the parent's deadline, not a limit of its own")
    (is (= (:deadline-ms parent-limit) (get-in opts' [:run-time-limit :deadline-ms])))))

(deftest ^{:stratum 2} test-the-dag-starts-no-batch-past-the-deadline
  (let [now      (atom parent-start-ms)
        launched (atom [])
        [logger _] (log/collecting-logger)
        ;; root runs past the parent's deadline
        run-task (fn [task-def _]
                   (swap! launched conj (:task/id task-def))
                   (reset! now (:deadline-ms parent-limit))
                   (dag/ok {:task-id (:task/id task-def) :artifacts []
                            :metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}}))
        result (with-redefs [clock/now-ms (fn [] @now)
                             dag-orch/execute-single-task run-task]
                 (dag-orch/execute-plan-as-dag chain-plan {:logger logger
                                                           :execution/time-limit parent-limit}))]
    (is (= [root-id] @launched) "left never launches")
    (is (false? (:success? result)))
    (is (not (:cancelled? result)) "a timeout is not an operator stop")
    (is (= 1 (:tasks-unreached result)))
    (is (= :anomalies.executor/timeout (anomaly/subtype (:error result))))))

(deftest ^{:stratum 2} test-a-paused-dag-past-its-deadline-launches-nothing
  (let [launched (atom [])
        [logger _] (log/collecting-logger)
        result (with-redefs [clock/now-ms (constantly (:deadline-ms parent-limit))
                             dag-orch/execute-single-task (fn [task-def _]
                                                            (swap! launched conj (:task/id task-def))
                                                            (dag/ok {}))]
                 (dag-orch/execute-plan-as-dag chain-plan
                                               {:logger logger
                                                :control-state (doto (es/create-control-state) es/pause!)
                                                :execution/time-limit parent-limit}))]
    (is (empty? @launched))
    (is (= :anomalies.executor/timeout (anomaly/subtype (:error result))))))

(deftest ^{:stratum 2} test-a-paused-dags-deadline-ends-its-pause
  (testing "given a DAG paused with 50 ms left and a 10 s pause poll → its pause ends
            at the deadline, not at the next poll, and it launches nothing and times out"
    (let [launched (atom [])
          [logger _] (log/collecting-logger)
          start-ms (clock/now-ms)
          result (with-redefs [runner-defaults/pause-poll-interval-ms (constantly 10000)
                               dag-orch/execute-single-task (fn [task-def _]
                                                              (swap! launched conj (:task/id task-def))
                                                              (dag/ok {}))]
                   (dag-orch/execute-plan-as-dag chain-plan
                                                 {:logger logger
                                                  :control-state (doto (es/create-control-state) es/pause!)
                                                  :execution/time-limit {:time-limit-ms 50
                                                                         :deadline-ms (+ start-ms 50)}}))]
      (is (< (- (clock/now-ms) start-ms) 5000))
      (is (empty? @launched))
      (is (= :anomalies.executor/timeout (anomaly/subtype (:error result)))))))

(deftest ^{:stratum 2} test-a-task-failing-at-the-deadline-gives-the-timeout
  (testing "given root fails as the deadline passes and takes left down with it,
            so no task is ready → the DAG still returns the run's timeout"
    (let [now (atom parent-start-ms)
          [logger entries] (log/collecting-logger)
          result (with-redefs [clock/now-ms (fn [] @now)
                               dag-orch/execute-single-task
                               (fn [task-def _]
                                 (reset! now (:deadline-ms parent-limit))
                                 (dag/err :task-execution-failed "tests failed"
                                          {:task-id (:task/id task-def)}))]
                   (dag-orch/execute-plan-as-dag chain-plan {:logger logger
                                                             :execution/time-limit parent-limit}))]
      (is (false? (:success? result)))
      (is (= :anomalies.executor/timeout (anomaly/subtype (:error result))))
      (is (logged? entries :dag/deadline-passed)))))

(deftest ^{:stratum 2} test-a-rate-limit-cooldown-ends-at-the-deadline
  (testing "given root rate-limited for 10 minutes with 30 s left → the
            cooldown is cut to the 30 s, and the run then times out"
    (let [now (atom parent-start-ms)
          slept (atom [])
          [logger _] (log/collecting-logger)
          result (binding [resilience/*sleep!* (fn [wait-ms] (swap! slept conj wait-ms) (swap! now + wait-ms))]
                   (with-redefs [clock/now-ms (fn [] @now)
                                 dag-orch/execute-single-task (fn [task-def _] (rate-limited task-def "10 minutes"))]
                     (dag-orch/execute-plan-as-dag chain-plan {:logger logger
                                                               :execution/time-limit parent-limit})))]
      (is (= [(:time-limit-ms parent-limit)] @slept))
      (is (= :anomalies.executor/timeout (anomaly/subtype (:error result))))
      (is (= 100 (get-in result [:metrics :tokens])) "the rate-limited batch's spend is kept"))))

(deftest ^{:stratum 2} test-a-rate-limit-at-the-deadline-does-not-pause-the-run
  (testing "given root rate-limited for 3 hours, which would checkpoint and
            pause the run, and the deadline passed while it ran → the run
            times out, and no pause or resume hint is published"
    (let [now (atom parent-start-ms)
          stream (es/create-event-stream {:sinks []})
          [logger _] (log/collecting-logger)
          result (with-redefs [clock/now-ms (fn [] @now)
                               dag-orch/execute-single-task
                               (fn [task-def _]
                                 (reset! now (:deadline-ms parent-limit))
                                 (rate-limited task-def "3 hours"))]
                   (dag-orch/execute-plan-as-dag chain-plan {:logger logger
                                                             :event-stream stream
                                                             :execution/time-limit parent-limit}))
          published (set (map :event/type (es/get-events stream)))]
      (is (not (:paused? result)))
      (is (= :anomalies.executor/timeout (anomaly/subtype (:error result))))
      (is (not (contains? published :dag/paused)))
      (is (not (contains? published :dag/resume-hint))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.run-deadline-inheritance-test))
