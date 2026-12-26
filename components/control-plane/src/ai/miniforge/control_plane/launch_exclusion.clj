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

(defn ^{:stratum 2} invoke! [root owner stopped? prepare]
  ;; Ticket withdrawal can return before the launch agent leaves preparation.
  ;; Close entry first, then join only an in-flight callback. Monitor acquisition
  ;; preserves interruption. Never await a queued turn or a provider response.
  (let [open? (volatile! true)]
    (try+
      (grant/with-run-attempt! root owner stopped? (partial prepare! open? prepare))
      (finally
        (vreset! open? false)
        (locking open? nil)))))

(comment ::bounded-controller-callbacks)
