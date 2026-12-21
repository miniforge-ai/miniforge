;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.kubernetes-target.pod-exit
  "Never count a container's exit more than once, even across Pods."
  (:require [ai.miniforge.kubernetes-target.container-exit :as exit]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} confirmed? [pod required-name]
  (some? (exit/confirmed-ids pod required-name)))

(defn ^{:stratum 0} group-exited? [pods required-name]
  (and (vector? pods) (not (empty? pods))
       (let [groups (mapv #(exit/confirmed-ids % required-name) pods)
             ids (mapcat identity groups)]
         (and (every? some? groups) (= (count ids) (count (set ids)))))))

(comment ::container-evidence-only)
