;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment.conformance.egress.acquisitions
  "Coordinate egress acquisitions and cleanup when the deadline interrupts a
   hook that can keep running. There is one serial acquisition worker."
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.lifecycle.support :as support]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} state
  []
  (atom {:closed? false :acquiring? false}))

(defn- ^{:stratum 0} release!
  [{:keys [acquisition-state] :as w}]
  (locking acquisition-state
    (support/uninterruptible #(fx/release-all! w))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} close!
  "Fence subsequent acquisitions before cleanup. A still-pending acquisition
   makes cleanup unconfirmed, even if all currently known leases are gone."
  [{:keys [acquisition-state] :as w}]
  (let [[before _] (swap-vals! acquisition-state assoc :closed? true)
        cleaned? (release! w)]
    (and cleaned? (not (:acquiring? before)))))

(defn ^{:stratum 1} acquire!
  "Acquire only while the check is open. A call that completes after closure
   also releases its late lease; the closing thread need not wait for it."
  [{:keys [acquisition-state] :as w} acting]
  (let [[before _] (swap-vals! acquisition-state #(cond-> % (not (:closed? %)) (assoc :acquiring? true)))]
    (when-not (:closed? before)
      (let [environment (try
                          (let [request (fx/request w acting)]
                            (fx/acquire w acting (cond-> request
                                                   (:hosted-worker? w) (assoc :environment/placement-id (lease/request-digest request)))))
                          (finally
                            (let [[prior _] (swap-vals! acquisition-state assoc :acquiring? false)]
                              (when (:closed? prior)
                                (release! w)))))]
        (when-not (:closed? @acquisition-state)
          environment)))))

(comment
  (state))
