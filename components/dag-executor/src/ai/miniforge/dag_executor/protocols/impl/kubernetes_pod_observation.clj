;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-pod-observation
  "Verify the observed Pod against the exact Job creation receipt before admission."
  (:require [ai.miniforge.dag-executor.protocols.impl.kubernetes-defaults :as defaults]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-resources :as resources]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-pod-identity :as identity]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-task-token :as token]
            [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
            [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
            [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
            [ai.miniforge.dag-executor.result :as result]
            [ai.miniforge.kubernetes-target.interface :as target]
            [cheshire.core :as json]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unconfirmed []
  (result/err :pod-owner-unconfirmed (messages/t :kubernetes/pod-owner-unconfirmed)))

(defn- ^{:stratum 0} containers-ready?
  "True when, in the `observed` Pod JSON, every container
   `resources/pod-containers` names is ready and has not terminated."
  [observed]
  (let [statuses (into {} (map (fn [status] [(get status "name") status]))
                       (get-in observed ["status" "containerStatuses"]))]
    (every? (fn [container]
              (let [status (get statuses container)]
                (and (true? (get status "ready"))
                     (nil? (get-in status ["state" "terminated"])))))
            resources/pod-containers)))

(defn- ^{:stratum 0} admissible? [job pod-name]
  (and (not (.isInterrupted (Thread/currentThread)))
       (every? (partial m/validate target/IdentityText)
               [pod-name (:namespace job) (:job-name job) (:job-uid job)])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-and-confirm! [executable job request-timeout-ms pod-name]
  (let [until (deadline/after-ms request-timeout-ms)
        binary (if (nil? executable) (:executable (defaults/data)) executable)
        args [binary "get" "pod" "-n" (:namespace job) "-o" "json"
              (str "--request-timeout=" request-timeout-ms "ms") "--" pod-name]
        {:keys [exit out]} (command/run! until args)
        pod (when (= 0 exit) (json/parse-string-strict out))
        observed (identity/confirmed job pod-name pod)
        disabled? (and observed (token/mount-disabled? (get pod "spec")))]
    (cond
      (or (not observed) (.isInterrupted (Thread/currentThread)) (deadline/expired? until)) (unconfirmed)
      (not (containers-ready? pod))
      (result/err :pod-failed (messages/t :kubernetes/containers-not-ready))
      disabled? (result/ok observed)
      :else (result/err :pod-token-unconfirmed (messages/t :kubernetes/pod-token-unconfirmed)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify! [executable job request-timeout-ms {:keys [pod-name]}]
  (if-not (admissible? job pod-name)
    (unconfirmed)
    (try+
      (read-and-confirm! executable job request-timeout-ms pod-name)
      (catch Exception e
        (when (instance? InterruptedException e)
          (.interrupt (Thread/currentThread)))
        (unconfirmed)))))

(comment (admissible? {} "example"))
