;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.reliability.engine
  "ReliabilityEngine — periodic SLI computation, SLO checking, and budget tracking.

   Layer 0: Engine record and creation
   Layer 1: Compute cycle (stateful, emits events)"
  (:require
   [ai.miniforge.reliability.degradation :as degradation]
   [ai.miniforge.reliability.dependency-health :as dependency-health]
   [ai.miniforge.reliability.sli :as sli]
   [ai.miniforge.reliability.slo :as slo]
   [ai.miniforge.reliability.budget :as budget]
   [ai.miniforge.event-stream.interface.stream :as stream]
   [ai.miniforge.event-stream.interface.events :as events]
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

;; Config loading
(def ^{:stratum 0} ^:private defaults
  (-> (io/resource "config/reliability/defaults.edn") slurp edn/read-string))

;; Engine record
(defrecord ^{:stratum 0} ReliabilityEngine
           [event-stream   ; event stream atom for emitting events
            state          ; atom: {:slis [...] :slo-checks [...] :budgets {...} :mode :nominal}
            config])  ; {:windows [:7d] :tiers [:standard :critical] :dependency-health {...}}

;; Pipeline stages
(defn- ^{:stratum 0} check-all-slos-across-tiers
  "Check SLOs for all SLI results across all tier/window combinations."
  [all-slis tiers windows slo-targets]
  (vec
   (for [tier tiers
         window windows
         :let [window-slis (filter #(= window (:sli/window %)) all-slis)
               checks (slo/check-all-slos window-slis tier slo-targets)]
         check checks]
     (assoc check :slo/tier tier))))

(defn- ^{:stratum 0} compute-budgets
  "Compute error budgets for all enforced SLO checks."
  [all-slo-checks]
  (into {}
        (for [{:keys [sli/name slo/actual slo/target slo/tier slo/window]}
              all-slo-checks
              :let [{:keys [error-budget/remaining error-budget/burn-rate]}
                    (budget/compute-error-budget actual target
                                                 (contains? slo/inverted-slis name))]]
          [[name tier window]
           (budget/error-budget remaining burn-rate tier name window)])))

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

(defn ^{:stratum 0} current-state
  [engine]
  @(:state engine))

(defn ^{:stratum 0} current-mode
  [engine]
  (:mode @(:state engine)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} merge-engine-config
  [config]
  (let [base-config {:windows (:default-windows defaults)
                     :tiers (:default-tiers defaults)
                     :degradation-policy (:degradation-policy defaults)
                     :dependency-health dependency-health/default-config
                     :slo-targets slo/default-targets}
        merged-config (merge base-config config)]
    (assoc merged-config
           :degradation-policy
           (merge (:degradation-policy base-config)
                  (:degradation-policy config))
           :dependency-health
           (merge (:dependency-health base-config)
                  (:dependency-health config)))))

(defn- ^{:stratum 1} dependency-health-event
  "Pick the right event constructor for a transition."
  [event-stream current previous-status]
  (if (recovered-from-unhealthy? previous-status (:dependency/status current))
    (events/dependency-recovered event-stream current previous-status)
    (events/dependency-health-updated event-stream current previous-status)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-engine
  "Create a ReliabilityEngine.

   Arguments:
     event-stream - event stream atom (from event-stream/create-event-stream)
     config       - optional map:
       :windows - vector of windows to compute (default [:7d])
       :tiers   - vector of tiers to check (default [:standard :critical])
       :slo-targets - custom SLO targets (default: slo/default-targets)"
  [event-stream & [config]]
  (->ReliabilityEngine
   event-stream
   (atom {:slis []
          :slo-checks []
          :budgets {}
          :dependency-health {}
          :dependency-health-state {}
          :mode :nominal
          :last-computed-at nil})
   (merge-engine-config config)))

(defn- ^{:stratum 2} emit-dependency-health-events!
  [event-stream prior-projection current-projection]
  (doseq [{:keys [previous current]} (dependency-health-delta prior-projection current-projection)]
    (let [previous-status (:dependency/status previous)]
      (stream/publish! event-stream
                       (dependency-health-event event-stream current previous-status)))))

;------------------------------------------------------------------------------ Layer 3

;; Compute cycle
(defn ^{:stratum 3} compute-cycle!
  "Execute one reliability computation cycle.

   1. Compute all SLIs for each configured window
   2. Check SLOs for each configured tier
   3. Compute error budgets
   4. Emit reliability events to event stream
   5. Return degradation recommendation

   Arguments:
     engine  - ReliabilityEngine
     metrics - map of collected metrics (see sli/compute-all-slis)

   Returns:
     {:slis [...]
      :slo-checks [...]
      :budgets {...}
      :dependency-health {...}
      :breaches [...]
      :recommendation :nominal | :degraded | :safe-mode}"
  [engine metrics]
  (let [{:keys [event-stream state config]} engine
        {:keys [windows tiers slo-targets dependency-health degradation-policy]} config
        prior-dependency-state (:dependency-health-state @state)
        prior-dependency-health (:dependency-health @state)
        dependency-incidents (:dependency/incidents metrics)
        dependency-recoveries (:dependency/recoveries metrics)
        computed-at (java.util.Date.)
        all-slis (vec (mapcat #(sli/compute-all-slis metrics %) windows))
        all-slo-checks (check-all-slos-across-tiers all-slis tiers windows slo-targets)
        breaches (slo/breached-slos all-slo-checks)
        budgets (compute-budgets all-slo-checks)
        next-dependency-state (dependency-health/apply-signals
                               prior-dependency-state
                               dependency-incidents
                               dependency-recoveries
                               dependency-health
                               computed-at)
        dependency-health-projection (dependency-health/project-health
                                      next-dependency-state
                                      dependency-health)
        recommendation (:mode (degradation/recommendation
                               budgets
                               dependency-health-projection
                               degradation-policy))]
    (when event-stream
      (doseq [sli-result all-slis]
        (stream/publish! event-stream
                         (events/sli-computed event-stream
                                              (:sli/name sli-result)
                                              (:sli/value sli-result)
                                              (:sli/window sli-result))))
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
      (emit-dependency-health-events! event-stream
                                      prior-dependency-health
                                      dependency-health-projection))
    (reset! state {:slis all-slis
                   :slo-checks all-slo-checks
                   :budgets budgets
                   :dependency-health dependency-health-projection
                   :dependency-health-state next-dependency-state
                   :mode recommendation
                   :last-computed-at computed-at})
    {:slis all-slis
     :slo-checks all-slo-checks
     :budgets budgets
     :dependency-health dependency-health-projection
     :breaches breaches
     :recommendation recommendation}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def stream (stream/create-event-stream {:sinks []}))
  (def eng (create-engine stream))

  (def now (java.util.Date.))
  (def sample-metrics
    {:workflow-metrics [{:status :completed :timestamp now}
                        {:status :completed :timestamp now}
                        {:status :failed :timestamp now}]})

  (compute-cycle! eng sample-metrics)

  :leave-this-here)
