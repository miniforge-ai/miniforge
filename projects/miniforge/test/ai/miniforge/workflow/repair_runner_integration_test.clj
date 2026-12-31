;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.repair-runner-integration-test
  "Script phase responses only. Drive the real runner, redirect, disk
   checkpoint and resume, including child option construction."
  (:require [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.phase.interface.repair-memory :as memory]
            [ai.miniforge.workflow.checkpoint-store :as store]
            [ai.miniforge.workflow.dag-sub-workflow :as dag]
            [ai.miniforge.workflow.isolation-test-support :as isolation]
            [ai.miniforge.workflow.runner :as runner]
            [clojure.test :refer [deftest is use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} task {:task/id :repair :task/description "repair"})

(def ^{:stratum 0} parent
  {:execution/mode :local
   :execution/workflow {:workflow/pipeline [{:phase :implement :budget {:iterations 3}}
                                            {:phase :verify :on-fail :implement}]}
   :execution/opts {:create-pr? false :repair-memory/read? (constantly true)}
   :execution/repair-memory {:private "parent only"}})

(defn- ^{:stratum 0} allow-task? [{:keys [scope attempt purpose destination]}]
  (and (uuid? attempt) (= :repair (:task scope))
       (= :repair purpose) (= :implementer destination)))

(defn- ^{:stratum 0} phase-result [phase status]
  (cond-> {:name phase :started-at 0 :status status
           :result (if (= :failed status)
                     {:status :error :error {:message "check failed"}}
                     {:status :success :output {}})}
    (= :failed status) (assoc :verdict :repair-requested)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scripted [trace responses saved ctx]
  (let [phase (:execution/current-phase ctx)
        status (or (first @responses) :completed)]
    (swap! trace conj [phase (memory/recent ctx)])
    (when (= 4 (count @trace))
      (reset! saved (store/load-checkpoint-data (:execution/id ctx)
                                                {:checkpoint/root (:execution/checkpoint-root ctx)})))
    (swap! responses next)
    (assoc ctx :phase (phase-result phase status))))

(deftest ^{:stratum 1} child-policy-is-explicit
  (let [enabled (assoc-in parent [:execution/opts :repair-memory/task-read?] allow-task?)
        opts (dag/task-sub-opts enabled task)]
    (is (identical? allow-task? (:repair-memory/read? opts)))
    (is (not (contains? opts :execution/repair-memory)))
    (is (not (contains? opts :repair-memory/task-read?)))
    (is (nil? (:repair-memory/read? (dag/task-sub-opts parent task))))
    (is (nil? (:repair-memory/read? (dag/task-sub-opts enabled))))
    (is (nil? (:repair-memory/read? (dag/task-sub-opts (assoc enabled :execution/mode :governed) task))))
    (is (nil? (:repair-memory/read? (dag/task-sub-opts
                                     (assoc-in enabled [:execution/opts :execution-mode] :governed) task))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} retry-redirect-and-resume
  (let [trace (atom [])
        saved (atom nil)
        responses (atom [:retrying :completed :failed :completed :completed])
        enabled (assoc-in parent [:execution/opts :repair-memory/task-read?] allow-task?)
        opts (assoc (dag/task-sub-opts enabled task) :event-stream (events/create-event-stream {:sinks []}))
        workflow (dag/task-sub-workflow task enabled)
        input (dag/task-sub-input task enabled)
        enter (partial scripted trace responses saved)]
    (with-redefs [runner/build-pipeline
                  (fn [wf] (mapv (fn [entry] {:name (:phase entry) :config entry :enter enter})
                                 (:workflow/pipeline wf)))]
      (let [live (runner/run-pipeline workflow input opts)
            [phase rows] (get @trace 3)]
        (is (= :completed (:execution/status live)))
        (is (= [:implement :implement :verify :implement :verify] (mapv first @trace)))
        (is (= :implement phase))
        (is (nil? (second (first @trace))))
        (is (= [:retrying :completed :failed] (mapv :outcome rows)))
        (is (some? (:machine-snapshot @saved)))
        (when-let [snapshot (:machine-snapshot @saved)]
          (doseq [allowed? [true false]]
            (reset! trace [])
            (let [resume (assoc opts :resume-machine-snapshot (assoc snapshot :execution/id (random-uuid))
                                :resume-phase-results (:phase-results @saved)
                                :repair-memory/read? (if allowed? allow-task? (constantly false)))
                  result (runner/run-pipeline workflow input resume)]
              (is (= :completed (:execution/status result)))
              (is (= [:implement :verify] (mapv first @trace)))
              (is (= (when allowed? rows) (second (first @trace)))))))))))

(use-fixtures :once isolation/with-isolated-host)
