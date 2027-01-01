;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.dag-batch-limit-test
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.workflow.dag-loop :as scheduler]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} progress-can-require-more-than-101-batches
  (let [ids (vec (repeatedly 102 random-uuid))
        [logger _] (log/collecting-logger)]
    (doseq [chain? [true false]]
      (let [seen (atom [])
            execute (fn [{id :task/id} _]
                      (swap! seen conj id)
                      (dag/ok {:task-id id :status :implemented}))
            task (fn [i id]
                   [id {:task/id id :task/description "Build"
                        :task/deps (if (and chain? (pos? i)) [(ids (dec i))] [])}])
            tasks (into {} (map-indexed task ids))
            result (scheduler/execute-dag-loop tasks {:max-parallel (if chain? 4 1)} logger execute)]
        (is (true? (:success? result)))
        (is (= (frequencies ids) (frequencies @seen)))
        (when chain? (is (= ids @seen)))))))

(deftest ^{:stratum 0} a-stalled-scheduler-remains-bounded
  (let [id (random-uuid)
        tasks {id {:task/id id :task/deps []}}
        [logger _] (log/collecting-logger)
        calls (atom 0)
        empty-batch (fn [_ _ _]
                      (when (> (swap! calls inc) 101)
                        (throw (ex-info "Unbounded batch retry" {})))
                      {})]
    (with-redefs [scheduler/execute-tasks-batch empty-batch]
      (let [result (scheduler/execute-dag-loop tasks {} logger identity)]
        (is (false? (:success? result)))
        (is (zero? (:tasks-completed result)))
        (is (= 101 @calls))))))

(comment ::batch-limit)
