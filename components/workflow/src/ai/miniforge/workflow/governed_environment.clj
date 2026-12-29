;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.governed-environment
  "Acquire a capsule only after securing its host worktree; transfer both or neither."
  (:require [ai.miniforge.workflow.boundary.environment-ownership :as ownership]
            [ai.miniforge.workflow.environment-records :as records]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} host-worktree-config
  "CONFIG as the host worktree is acquired with: cut from
   `:host-base-branch`, the run's spec branch, when CONFIG has one, since a
   DAG task's parents' branches are in their capsules, not on the host.
   Its capsule's merge parents are left out, and with no host base its
   parent's `:branch` too. A config without either is unchanged."
  [{:keys [host-base-branch] :as config}]
  (cond-> (dissoc config :host-base-branch :workspace/merge-parents)
    host-base-branch (assoc :branch host-base-branch)
    (and (nil? host-base-branch) (contains? config :workspace/merge-parents)) (dissoc :branch)))

(defn- ^{:stratum 0} attach-capsule [worktree executor workflow-id mode config ports]
  (when-let [capsule (records/build executor workflow-id mode (dissoc config :host-base-branch) ports)]
    (assoc capsule
           ;; The checkout inside the capsule, where capsule-side git runs;
           ;; :worktree-path below is the host worktree.
           :capsule-workdir (:worktree-path capsule)
           :worktree-path (:worktree-path worktree)
           :worktree-executor (:executor worktree)
           :worktree-environment-id (:environment-id worktree))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acquire! [executor workflow-id mode config ports]
  (let [registry ((:create-registry ports) {:worktree {}})
        worktree-executor ((:select-exec ports) registry :preferred :worktree)]
    (when-let [worktree (when worktree-executor
                          (records/build worktree-executor workflow-id mode (host-worktree-config config) ports))]
      (ownership/transfer! worktree-executor (:environment-id worktree)
                           (partial attach-capsule worktree executor workflow-id mode config ports)))))

(comment ::governed-acquisition-lifetime)
