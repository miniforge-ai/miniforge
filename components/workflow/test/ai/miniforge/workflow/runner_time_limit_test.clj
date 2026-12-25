;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-time-limit-test
  "A governed run's wall-clock limit (N11 §2.2): the runner computes it
   before acquisition and gives it to the capsule. A local run has no
   limit."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag-exec]
   [ai.miniforge.workflow.governed-environment :as governed]
   [ai.miniforge.workflow.runner-defaults :as defaults]
   [ai.miniforge.workflow.runner-environment :as environment]
   [ai.miniforge.workflow.runner-preparation :as preparation]
   [ai.miniforge.workflow.runner-time-limit :as time-limit]
   [clojure.test :refer [deftest is testing]]))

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

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private configured-limit-ms (* 1000 configured-limit-seconds))

(def ^{:stratum 1} ^:private configured-workflow
  {:workflow/id :test
   :workflow/config {:max-total-time-seconds configured-limit-seconds}})

(def ^{:stratum 1} ^:private run-limit
  "A run's :run-time-limit, `limit-seconds` from `start-ms`."
  {:time-limit-ms (* 1000 limit-seconds) :deadline-ms (+ start-ms (* 1000 limit-seconds))})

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} with-run-time-limit-test
  (testing "a governed run takes its workflow's :max-total-time-seconds"
    (is (= {:time-limit-ms configured-limit-ms :deadline-ms (+ start-ms configured-limit-ms)}
           (:run-time-limit (time-limit/with-run-time-limit
                             configured-workflow {:execution-mode :governed} start-ms)))))
  (testing "without one it takes the runner default"
    (is (= (* 60 60) (defaults/governed-time-limit-seconds))
        "the shipped default is N11 §5.3's one hour")
    (is (= (* 1000 (defaults/governed-time-limit-seconds))
           (get-in (time-limit/with-run-time-limit
                    {:workflow/id :test} {:execution-mode :governed} start-ms)
                   [:run-time-limit :time-limit-ms]))))
  (testing "a local run has no limit, whatever its workflow sets"
    (is (= {:execution-mode :local}
           (time-limit/with-run-time-limit configured-workflow {:execution-mode :local} start-ms)))
    (is (= {} (time-limit/with-run-time-limit configured-workflow {} start-ms)))))

(deftest ^{:stratum 2} governed-env-config-carries-the-limit-test
  (testing "the env-config the capsule executor receives has :time-limit-ms"
    (let [seen (atom nil)
          fns  {:create-registry (constantly :registry)
                :select-exec     (constantly ::capsule)
                :executor-type   (constantly :docker)}]
      (with-redefs [environment/dag-executor-fns (constantly fns)
                    governed/acquire! (fn [_ _ _ env-config _] (reset! seen env-config) {:executor ::capsule})]
        (environment/acquire-execution-environment! :wf {:execution-mode :governed
                                                         :time-limit-ms  configured-limit-ms}))
      (is (= configured-limit-ms (:time-limit-ms @seen))))))

(deftest ^{:stratum 2} the-context-carries-the-run-limit-test
  (let [built (preparation/build-initial-context
               {:workflow/id :t :workflow/version "1.0.0" :workflow/pipeline [{:phase :done}]}
               {:task "x"}
               {:execution-mode :governed :executor ::capsule :environment-id "env-1"
                :worktree-path "/host/worktrees/task-1" :capsule-workdir "/workspace"
                :run-time-limit run-limit}
               (constantly nil))]
    (is (= run-limit (:execution/time-limit built)))))

(deftest ^{:stratum 2} preparation-gives-the-capsule-the-limit-test
  (testing "a governed acquisition asks for the run's limit, and opts' carry
            the deadline computed before it"
    (let [[env-opts opts'] (capture-acquisition configured-workflow {:execution-mode :governed})]
      (is (= configured-limit-ms (:time-limit-ms env-opts)))
      (is (= {:time-limit-ms configured-limit-ms :deadline-ms (+ start-ms configured-limit-ms)}
             (:run-time-limit opts')))))
  (testing "a pre-acquired governed capsule still bounds the run"
    (let [capsule (reify dag-exec/TaskExecutor (executor-type [_] :docker))
          [env-opts opts'] (capture-acquisition configured-workflow
                                                {:execution-mode :governed
                                                 :executor capsule :environment-id "env-1"})]
      (is (nil? env-opts) "nothing is acquired")
      (is (= configured-limit-ms (get-in opts' [:run-time-limit :time-limit-ms])))))
  (testing "a local acquisition asks for no limit"
    (let [[env-opts opts'] (capture-acquisition configured-workflow {:execution-mode :local})]
      (is (some? env-opts))
      (is (nil? (:time-limit-ms env-opts)))
      (is (not (contains? opts' :run-time-limit))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.runner-time-limit-test))
