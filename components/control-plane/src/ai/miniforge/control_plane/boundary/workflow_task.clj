;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-task
  "Separate provider acquisition and agent submission with fresh attempt checks."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.launch-exclusion :as exclusion]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.control-plane.workflow-runtime :as runtime]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :workflow-task/uncertain) {}))

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :workflow-task/unavailable) {}))

(defn- ^{:stratum 0} ready? [{:keys [controller pin] :as host} task]
  (let [subject [:tenant/id :authority/root-id]]
    (and (uuid? task) (some? (:root pin)) (vector? (:executor-types host))
         (= (select-keys pin subject) (select-keys controller subject))
         (every? #(fn? (% host)) [:stop-flag :current? :policy? :available? :authorize-task?
                                  :reserve! :acquire! :read-task! :observe! :retain! :submit! :record-failure!]))))

(defn- ^{:stratum 0} active? [{:keys [authorize-task?] :as host} stopped? action task choice]
  (and (false? @stopped?) (runtime/eligible? host choice)
       (true? (authorize-task? action task choice)) (false? @stopped?)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} unavailable! [{:keys [record-failure!]} owner task]
  (let [error {:execution/error :no-conformant-capsule}]
    (if (true? (record-failure! owner task error))
      (anomaly/anomaly :unavailable (messages/t :workflow-task/unavailable) error)
      (uncertain))))

(defn- ^{:stratum 1} acquire! [{:keys [reserve! acquire!] :as host} stopped? task choice]
  (cond
    (not (active? host stopped? :acquire task choice)) (refused)
    (not (true? (reserve! task choice))) (uncertain)
    (not (active? host stopped? :acquire task choice)) (uncertain)
    (true? (acquire! task choice)) true
    :else (uncertain)))

(defn- ^{:stratum 1} submit! [{:keys [read-task! observe! submit!] :as host} stopped? owner task stored]
  (let [{:keys [selection receipt]} stored]
    ;; Verify against the signed allowlist before observing any provider. Retention
    ;; may take time. Repeat the independent provider check at the actual handoff.
    (if (and (map? receipt) (= task (:task-id receipt)) (= owner (:owner selection))
             (active? host stopped? :submit task selection)
             (runtime/confirm! host owner selection receipt)
             (= stored (read-task! owner task))
             (= (:evidence/runtime-class selection) (observe! owner receipt))
             (active? host stopped? :submit task selection)
             (true? (submit! task selection receipt)))
      true
      (uncertain))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke! [{:keys [pin stop-flag read-task!] :as host} owner task action preference]
  (try+
    (if (ready? host task)
      (let [stopped? (stop-flag (:workflow/id owner))
            acquire (fn []
                      (if-let [choice (runtime/select host owner preference)]
                        (partial acquire! host stopped? task choice)
                        (unavailable! host owner task)))
            submit (fn [] (partial submit! host stopped? owner task (read-task! owner task)))]
        (exclusion/invoke! (:root pin) owner stopped? (case action :acquire acquire :submit submit)))
      (refused))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::no-host-fallback)
