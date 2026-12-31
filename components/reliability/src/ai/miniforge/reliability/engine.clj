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

   Layer 0: Engine state and budget calculations
   Layer 1: Configuration and cycle calculation
   Layer 2: Construction and publication"
  (:require
   [ai.miniforge.reliability.degradation :as degradation]
   [ai.miniforge.reliability.dependency-health :as dependency-health]
   [ai.miniforge.reliability.sli :as sli]
   [ai.miniforge.reliability.slo :as slo]
   [ai.miniforge.reliability.budget :as budget]
   [ai.miniforge.reliability.dependency-batch :as batch]
   [ai.miniforge.reliability.cycle-events :as cycle-events]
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

(defn- ^{:stratum 1} calculate [prior metrics config now]
  (let [{:keys [windows tiers slo-targets dependency-health degradation-policy]} config
        slis (vec (mapcat #(sli/compute-all-slis metrics %) windows))
        checks (check-all-slos-across-tiers slis tiers windows slo-targets)
        budgets (compute-budgets checks)
        [rolling cutoffs] (batch/advance prior metrics dependency-health now)
        health (dependency-health/project-health rolling dependency-health)]
    {:slis slis
     :slo-checks checks
     :budgets budgets
     :dependency-health health
     :dependency-health-state rolling
     :dependency-probe-cutoffs cutoffs
     :mode (:mode (degradation/recommendation budgets health degradation-policy))
     :last-computed-at now}))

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
          :dependency-probe-cutoffs {}
          :mode :nominal
          :last-computed-at nil})
   (merge-engine-config config)))

(defn ^{:stratum 2} compute-cycle!
  "Compute SLIs over retained windows and apply only new dependency signals.
   Publish changed projections before committing the new rolling state."
  [{:keys [event-stream state config]} metrics]
  ;; A timed-out CLI future can still be publishing. A subscriber on this
  ;; thread must defer its own cycle instead of replacing the in-flight one.
  (when-not (Thread/holdsLock state)
    (locking state
      (let [prior @state
            computed (calculate prior metrics config (java.util.Date.))
            result (-> computed
                       (select-keys [:slis :slo-checks :budgets :dependency-health])
                       (assoc :breaches (slo/breached-slos (:slo-checks computed))
                              :recommendation (:mode computed)))]
        (when event-stream
          (cycle-events/publish! event-stream (:dependency-health prior) result))
        (reset! state computed)
        result))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (def eng (create-engine nil))

  (def now (java.util.Date.))
  (def sample-metrics
    {:workflow-metrics [{:status :completed :timestamp now}
                        {:status :completed :timestamp now}
                        {:status :failed :timestamp now}]})

  (compute-cycle! eng sample-metrics)

  :leave-this-here)
