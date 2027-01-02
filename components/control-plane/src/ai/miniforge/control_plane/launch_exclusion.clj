;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.launch-exclusion
  "API surface class 1: keep the caller's storage exclusions through all admitted worker callbacks."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} linked-record-count
  "One destination snapshot plus parent or source checks before publication, after retention and at handoff."
  4)

(defn- ^{:stratum 0} call! [{:keys [open? critical]} operation]
  (let [refuse #(anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {})
        ;; Keep the throwable off the wire and out of the coordinator agent.
        capture! (fn [thrown]
                   (if-let [cause (failure/critical-cause thrown)]
                     (do (vreset! critical cause) (refuse))
                     (cleanup/propagate! thrown)))]
    (locking open?
      (if @open? (cleanup/on-failure! operation capture!) (refuse)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare! [gate prepare]
  (let [handoff (call! gate prepare)]
    (if (fn? handoff) (partial call! gate handoff) handoff)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke!
  ([root owner stopped? prepare]
   (invoke! :single root owner stopped? prepare))
  ([scope root owner stopped? prepare]
   ;; Close entry on withdrawal and join only an in-flight callback, preserving interruption.
   (let [open? (volatile! true)
         critical (volatile! nil)
         checked (partial prepare! {:open? open? :critical critical} prepare)
         result (try+
                  (case scope
                    :single (grant/with-run-attempt! root owner stopped? checked)
                    (:delegated :recovery) (grant/with-run-attempt! root owner stopped? checked linked-record-count))
                  (finally
                    (vreset! open? false)
                    (locking open? nil)))]
     (if-let [cause @critical] (cleanup/propagate! cause) result))))

(comment ::bounded-controller-callbacks)
