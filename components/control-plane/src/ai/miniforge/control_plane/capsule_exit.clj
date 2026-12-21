;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-exit
  "An observation about one signed Pod, not the Job or the workflow."
  (:require [ai.miniforge.control-plane.capsule-identity :as capsule]
            [ai.miniforge.kubernetes-target.interface :as target]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} task-container
  "The regular workload in the DAG executor's Kubernetes Job."
  "task")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe [host stored {:keys [pod] :as live}]
  (if (and (capsule/matches? host stored live)
           (target/containers-exited? pod task-container))
    (assoc (select-keys stored [:capsule/id :capsule/generation :job-uid :pod-uid])
           :termination/status :containers-exited
           :pod/resource-version (get-in pod ["metadata" "resourceVersion"]))
    {:termination/status :unconfirmed}))

(comment ::never-infer-exit-from-absence)
