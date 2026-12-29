;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-policy
  "Decide one intervention using current scoped access, not the historical workflow policy."
  (:require [ai.miniforge.control-plane.full-stop-schema :as schema]
            [ai.miniforge.policy-pack.interface.registry :as registry])
  (:import [java.time Duration Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} within? [^Instant start ^Instant end ^Instant at]
  (and (not (.isBefore at start)) (.isBefore at end)))

(defn ^{:stratum 0} current-session? [action session ^Instant now]
  (and (instance? Instant now)
       (schema/valid-session? session)
       (= (:action/requester action) (:requester session))
       (.isBefore now (:expires-at session))))

(defn- ^{:stratum 0} quorum? [access requester votes]
  (let [principals (mapv :principal votes)
        unique (set principals)]
    (and (= (count unique) (count principals))
         (>= (count unique) (:approval/min-approvers access))
         (every? (:approval/eligible access) unique)
         (or (not (:approval/require-different-principal? access))
             (not (contains? unique (:principal requester)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} allowed-now? [access session now]
  (let [{:keys [workflow-patterns time-windows require-mfa?]} (:rbac/constraints access)
        run-id (str (get-in access [:target :target-id]))]
    (and (true? (get-in access [:rbac/permissions :workflows :full-stop]))
         (or (not require-mfa?) (:mfa? session))
         (some #(registry/glob-matches? % run-id) workflow-patterns)
         (some #(within? (:start %) (:end %) now) time-windows))))

(defn- ^{:stratum 1} approved? [access action votes ^Instant now]
  (let [^Instant start (:action/timestamp action)
        lifetime (Duration/ofMillis (:approval/timeout-ms access))]
    (and (not (.isBefore now start))
         (neg? (.compareTo (Duration/between start now) lifetime))
         (schema/valid-votes? votes)
         (every? #(let [^Instant at (:timestamp %)]
                    (and (not (.isBefore at start)) (not (.isAfter at now)))) votes)
         (quorum? access (:action/requester action) votes))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} permits? [action session access receipt ^Instant now]
  (and (current-session? action session now)
       (schema/valid-access? access)
       (= (:action/requester action) (:requester access))
       (= (:action/target action) (:target access))
       (= (:mfa? receipt) (:mfa? session))
       (= (:action receipt) action)
       (= (:access receipt) access)
       (= :approved (:approval/status receipt))
       (allowed-now? access session now)
       (approved? access action (:approval/approvers receipt) now)))

(comment ::current-run-and-approval-must-agree)
