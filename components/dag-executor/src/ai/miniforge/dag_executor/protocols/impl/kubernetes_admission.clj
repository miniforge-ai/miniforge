;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-admission
  "Admit only a verified Job/Pod incarnation while preserving cancellation fences."
  (:require [ai.miniforge.dag-executor.protocols.executor :as executor]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-pod-observation :as observation]
            [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
            [ai.miniforge.dag-executor.result :as result]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} interrupted []
  (result/err :pod-interrupted (messages/t :kubernetes/pod-interrupted)))

(defn- ^{:stratum 0} reservation-fields [options]
  ;; Correlation only. Never accept target identity or authority from options.
  (let [{:capsule/keys [id generation]} (:capsule/reservation options)]
    (when (and (uuid? id) (pos-int? generation))
      {:capsule/id id :capsule/generation generation})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} retain-if-live!
  [cache {:keys [job-name task-id workdir options]} receipt pod]
  (let [pod-name (:pod-name pod)
        metadata (merge receipt pod (reservation-fields options))
        configuration (assoc options :metadata metadata)]
    (if (.isInterrupted (Thread/currentThread))
      (interrupted)
      (do
        (swap! cache assoc job-name pod-name)
        (result/ok (executor/create-environment-record
                    job-name :kubernetes task-id workdir configuration))))))

(defn- ^{:stratum 1} observed-or-interrupted [observed]
  (if (.isInterrupted (Thread/currentThread)) (interrupted) observed))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retain!
  [cache context executable timeout-ms receipt candidate]
  (if (.isInterrupted (Thread/currentThread))
    (interrupted)
    (-> (observation/verify! executable receipt timeout-ms candidate)
        observed-or-interrupted
        (result/and-then (partial retain-if-live! cache context receipt)))))

(comment (interrupted))
