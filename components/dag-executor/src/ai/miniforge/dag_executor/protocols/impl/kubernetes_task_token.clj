;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-task-token
  "N11 egress §10.5: check native Job and Pod replies after admission mutations.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} token-free-source? [source]
  (and (map? source) (not (contains? source "serviceAccountToken"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} no-token-projection? [volume]
  (and (map? volume)
       (or (not (contains? volume "projected"))
           (let [sources (get-in volume ["projected" "sources"])]
             (and (vector? sources) (every? token-free-source? sources))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} mount-disabled? [pod-spec]
  (let [volumes (get pod-spec "volumes" [])]
    (and (false? (get pod-spec "automountServiceAccountToken"))
         (vector? volumes)
         (every? no-token-projection? volumes))))

(comment (mount-disabled? {"automountServiceAccountToken" false}))
