;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.launch-exclusion
  "Keep the caller's storage exclusions through all admitted worker callbacks."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.execution-grant.interface :as grant]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} linked-record-count
  "One destination snapshot plus parent or source checks before publication, after retention and at handoff."
  4)

(defn- ^{:stratum 0} call! [open? operation]
  (locking open?
    (if @open?
      (operation)
      (anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare! [open? prepare]
  (let [handoff (call! open? prepare)]
    (if (fn? handoff) (partial call! open? handoff) handoff)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke!
  ([root owner stopped? prepare]
   (invoke! :single root owner stopped? prepare))
  ([scope root owner stopped? prepare]
   ;; Close entry on withdrawal and join only an in-flight callback, preserving interruption.
   (let [open? (volatile! true)
         checked (partial prepare! open? prepare)]
     (try+
       (case scope
         :single (grant/with-run-attempt! root owner stopped? checked)
         (:delegated :recovery) (grant/with-run-attempt! root owner stopped? checked linked-record-count))
       (finally
         (vreset! open? false)
         (locking open? nil))))))

(comment ::bounded-controller-callbacks)
