;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.launch-ticket
  "Only the decision to claim a ticket may retry. The handoff never runs in STM."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} issue [id stopped? budget]
  (let [{:record/keys [timeout-ms exit-timeout-ms]} budget
        per-record (+ (get budget :record/startup-timeout-ms 0) timeout-ms exit-timeout-ms)
        total (* (get budget :launch/record-count 1) per-record)]
    {:id id :stopped? stopped? :phase (ref :pending)
     :until (deadline/after-ms total) :reply (promise)}))

(defn ^{:stratum 0} pending? [{:keys [phase stopped? until]}]
  (and (= :pending @phase) (false? @stopped?) (deadline/live? until)))

(defn ^{:stratum 0} withdraw! [{:keys [phase id]}]
  (let [outcome (dosync (if (= :claimed @phase) :uncertain (ref-set phase :withdrawn)))]
    (boundary/launch-failure id outcome)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} claim! [{:keys [phase stopped?] :as ticket}]
  (dosync
   (ensure stopped?)
   (when (pending? ticket) (ref-set phase :claimed))))

(defn ^{:stratum 1} await! [{:keys [reply until] :as ticket}]
  (try+
    (let [timeout (Object.)
          result (deref reply (deadline/remaining-ms until) timeout)]
      (if (identical? timeout result) (withdraw! ticket) result))
    (catch InterruptedException _
      (try+ (withdraw! ticket) (finally (.interrupt (Thread/currentThread)))))))

(comment (pending? (issue :example (ref false) {:record/timeout-ms 1 :record/exit-timeout-ms 1})))
