;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.cycle-events
  "Publish a computed cycle on the engine's operator stream."
  (:require [ai.miniforge.event-stream.interface.stream :as stream]
            [ai.miniforge.event-stream.interface.events :as events]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dependency-health-delta
  [prior-projection current-projection]
  (keep (fn [[dependency-id projection]]
          (let [prior (get prior-projection dependency-id)]
            (when (not= prior projection)
              {:dependency/id dependency-id
               :previous prior
               :current projection})))
        current-projection))

(defn- ^{:stratum 0} recovered-from-unhealthy?
  "True when `previous-status` was a non-nil non-healthy state and
   `current-status` is `:healthy`. The first observation of a
   dependency (no prior status) is not a recovery."
  [previous-status current-status]
  (and previous-status
       (not= :healthy previous-status)
       (= :healthy current-status)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} dependency-health-event
  "Pick the right event constructor for a transition."
  [event-stream current previous]
  ;; The supervisory reset preserves the previous observation. If the
  ;; observation changed or failures remain, send the complete row.
  (let [status (:dependency/status previous)]
    (if (and (zero? (:dependency/failure-count current))
             (= (:dependency/last-observed-at previous) (:dependency/last-observed-at current))
             (recovered-from-unhealthy? status (:dependency/status current)))
      (events/dependency-recovered event-stream current status)
      (events/dependency-health-updated event-stream current status))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish!
  [event-stream prior {:keys [slis breaches budgets] health :dependency-health}]
  (doseq [result slis]
    (stream/publish! event-stream
                     (events/sli-computed event-stream (:sli/name result)
                                          (:sli/value result) (:sli/window result))))
  (doseq [{:keys [sli/name slo/target slo/actual slo/tier slo/window]} breaches]
    (stream/publish! event-stream
                     (events/slo-breach event-stream name target actual tier window)))
  (doseq [[_ b] budgets]
    (stream/publish! event-stream
                     (events/error-budget-update event-stream
                                                 (:error-budget/tier b)
                                                 (:error-budget/sli b)
                                                 (:error-budget/remaining b)
                                                 (:error-budget/burn-rate b)
                                                 (:error-budget/window b))))
  (doseq [{:keys [previous current]} (dependency-health-delta prior health)]
    (stream/publish! event-stream
                     (dependency-health-event event-stream current previous))))

(comment ::cycle-events)
