;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-exit
  "Read-only exit evidence. Never infer run containment or restart safety."
  (:require [ai.miniforge.control-plane.capsule-identity :as capsule]
            [ai.miniforge.control-plane.job-pods :as inventory]
            [ai.miniforge.control-plane.job-status :as status]
            [ai.miniforge.kubernetes-target.interface :as target]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unknown {:termination/status :unconfirmed})

(defn- ^{:stratum 0} identity-fields [stored]
  (select-keys stored [:capsule/id :capsule/generation :job-uid :pod-uid]))

(defn- ^{:stratum 0} pod-revision [pod]
  [(get-in pod ["metadata" "uid"]) (get-in pod ["metadata" "resourceVersion"])])

(defn- ^{:stratum 0} original [stored pods]
  (when-let [pod (first (filter #(= (:pod-uid stored) (get-in % ["metadata" "uid"])) pods))]
    ;; The native PodList supplies the type for items with omitted TypeMeta.
    (merge {"kind" "Pod" "apiVersion" "v1"} pod)))

(def ^{:stratum 0 :private true} task-container
  "The regular workload in the DAG executor's Kubernetes Job."
  "task")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe [host stored {:keys [pod] :as live}]
  (if (and (capsule/matches? host stored live)
           (target/containers-exited? pod task-container))
    (assoc (identity-fields stored)
           :termination/status :containers-exited
           :pod/resource-version (get-in pod ["metadata" "resourceVersion"]))
    unknown))

(defn- ^{:stratum 1} stopped? [job pods]
  (and (status/settled? job pods)
       (target/pod-group-exited? pods task-container)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe-job [host stored {:keys [job-before job pod-list] :as live}]
  (let [pods (when (and (map? job) (= job-before job))
               (inventory/accounted job (:retained-pod-uids host) pod-list))
        pod (original stored pods)]
    (if (and pod (capsule/matches? host stored (assoc live :pod pod)) (stopped? job pods))
      (assoc (identity-fields stored)
             :termination/status :job-and-pods-exited
             :job/resource-version (get-in job ["metadata" "resourceVersion"])
             :pod-list/resource-version (get-in pod-list ["metadata" "resourceVersion"])
             :pod/resource-versions (into {} (map pod-revision) pods))
      unknown)))

(comment ::never-infer-exit-from-absence)
