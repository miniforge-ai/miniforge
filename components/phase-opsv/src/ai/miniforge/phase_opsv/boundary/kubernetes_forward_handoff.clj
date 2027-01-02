;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff
  "Delay a fatal permit failure until the transaction has accounted for the launch attempt."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-execution :as execution]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unconfirmed!
  "Return true only when the deferred fatal error owns this diagnostic."
  [fatal reason]
  (when-let [error @fatal]
    (let [message (case reason
                    :effect/settlement-failure :effect/settlement-unconfirmed
                    :opsv/audit-failure :effect/audit-unconfirmed
                    :grant/revocation-failure :effect/revocation-unconfirmed)]
      (.addSuppressed ^Throwable error (ex-info (msg/ts message) {reason :unconfirmed}))
      true)))

(defn- ^{:stratum 0} account! [operation runtime input fatal]
  (try+ (execution/execute-forward! operation runtime input)
        (catch Object _
          (if-let [primary @fatal]
            (cleanup/after-failure! primary (partial cleanup/propagate! (:throwable &throw-context)))
            (throw+)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute-with! [launch! operation native runtime input]
  (let [interrupted? (volatile! false)
        fatal (volatile! nil)
        permit! (partial launch! runtime)
        defer! #(vreset! fatal %)
        kind (assoc operation
                    :invoke (partial (:invoke operation) defer!)
                    :native (partial native interrupted? permit! defer!)
                    :unconfirmed! (partial unconfirmed! fatal))]
    (try+
      (let [result (account! kind runtime input fatal)]
        (if-let [error @fatal] (throw+ error) result))
      (finally (when @interrupted? (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [operation native runtime input]
  (execute-with! dispatch/launch-if-current! operation native runtime input))

(comment ::retain-the-original-error-outside-the-durable-record)
