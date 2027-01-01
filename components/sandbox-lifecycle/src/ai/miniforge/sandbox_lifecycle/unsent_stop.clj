;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.sandbox-lifecycle.unsent-stop
  "Close a cancelled create after durable confirmation that no submission occurred."
  (:require
   [ai.miniforge.sandbox-lifecycle.cancellation-journal :as journal]
   [ai.miniforge.sandbox-lifecycle.cancellation-log :as log]
   [ai.miniforge.sandbox-lifecycle.early-stop :as stop]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [ai.miniforge.sandbox-lifecycle.start :as start]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prefix? [scope facts revision requested events]
  (let [[initial decision] events
        at (get decision "recordedAt")
        attempt (:request facts)]
    (case revision
      1 (and (= initial (start/requested scope facts requested (get initial "recordedAt")))
             (= decision (assoc scope "eventId" (settlement/event-id facts 2 attempt) "type" "sandbox.decided"
                                "position" 2 "producer" (:producer facts) "recordedAt" at "occurredAt" at
                                "payload" {"decision" "allow" "reasonCode" "authorized" "decisionRef" (str (:operation facts))})))
      2 (settlement/provisioned? scope facts attempt requested events)
      false)))

(defn- ^{:stratum 0} terminal [scope facts record origin at]
  (let [ref (get-in record [:decision :decision])
        position (+ 2 (:revision record))]
    (assoc scope "eventId" (settlement/event-id facts position ref) "type" "sandbox.transition"
           "producer" "controller" "position" position "occurredAt" at "recordedAt" at
           "payload" {"from" origin "to" "cancelled" "revision" (inc (:revision record)) "attemptRef" (str ref)})))

(defn- ^{:stratum 0} confirmed? [row event view]
  (let [{:keys [state projection]} (:ledger/entry row)]
    (and (= (get event "position") (:ledger/revision row) (:high state) (count (:events state)))
         (= (get-in event ["payload" "revision"]) (:revision state))
         (= event (peek (:events state))) (= view projection))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} close! [{:keys [db custody] :as ports} facts {:keys [revision] :as record} now]
  (let [scope {"version" "1.0" "tenantId" (str (:tenant facts)) "operationId" (str (:operation facts))}
        row (audit/load! db custody scope)
        {:keys [state projection]} (:ledger/entry row)
        {:keys [events high]} state
        n (inc revision)
        prior (get events n)
        at (get prior "recordedAt" (str now))
        requested (get-in events [0 "occurredAt"])
        origin (if (= 1 revision) "admitted" "provisioning")
        changed (if (= 1 revision) requested (get-in events [2 "recordedAt"]))
        initial {:action "create" :state origin :requestedAt requested :changedAt changed}
        view (assoc initial :state "cancelled" :changedAt at)
        event (terminal scope facts record origin at)]
    (when (and (log/held? ports) (= 1 (:first state)) (= high (:ledger/revision row) (count events))
               (<= n high (inc n)) (prefix? scope facts revision requested events)
               (settlement/ordered? (concat [requested] (map #(get % "recordedAt") (take n events)) [(:at record) at (str now)]))
               (= (:revision state) (if prior (inc revision) revision))
               (= projection (if prior view initial)) (or (not prior) (= prior event))
               (= {:ledger/revision (inc n)} (audit/save! db custody scope row event view))
               (confirmed? (audit/load! db custody scope) event view)
               (log/held? ports))
      at)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settle! [facts now ports requests]
  (let [record (some #(when (= (:operation facts) (:target %)) %) requests)
        id (:operation record)
        at (when (and (#{1 2} (:revision record)) (= id (journal/publish! ports record)))
             (close! ports facts record now))]
    (when (and at (stop/finish! ports (assoc record :at at) id "cancel" 3 "succeeded"))
      :cancelled)))

(comment (settle! {} nil {} []))
