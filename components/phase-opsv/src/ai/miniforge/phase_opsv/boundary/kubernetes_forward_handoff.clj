;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff
  "Delay a fatal permit release until the transaction has accounted for the submission."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-execution :as execution]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} account! [operation runtime input fatal]
  (try+ (execution/execute-forward! operation runtime input)
        (catch Object _
          (if-let [primary @fatal]
            (cleanup/after-failure! primary (partial cleanup/propagate! (:throwable &throw-context)))
            (throw+)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} execute! [operation native runtime input]
  (let [interrupted? (volatile! false)
        fatal (volatile! nil)
        permit! (partial dispatch/launch-if-current! runtime)
        invoke! (partial native interrupted? permit! #(vreset! fatal %))]
    (try+
      (let [result (account! (assoc operation :native invoke!) runtime input fatal)]
        (if-let [error @fatal] (throw+ error) result))
      (finally (when @interrupted? (.interrupt (Thread/currentThread)))))))

(comment ::retain-the-original-error-outside-the-durable-record)
