;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-forward-handoff
  "Delay a fatal permit release until the transaction has accounted for the submission."
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-execution :as execution]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} execute! [operation native runtime input]
  (let [interrupted? (volatile! false)
        fatal (volatile! nil)
        permit! (partial dispatch/launch-if-current! runtime)
        invoke! (partial native interrupted? permit! #(vreset! fatal %))]
    (try+
      (let [result (execution/execute-forward! (assoc operation :native invoke!) runtime input)]
        (if-let [error @fatal] (throw+ error) result))
      (finally (when @interrupted? (.interrupt (Thread/currentThread)))))))

(comment ::retain-the-original-error-outside-the-durable-record)
