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
(ns ai.miniforge.reliability.engine-test
  (:require
   [ai.miniforge.event-stream.interface.stream :as stream]
   [ai.miniforge.reliability.interface :as rel]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dependency-failure
  [overrides]
  (merge {:failure/class :failure.class/external
          :failure/source :external-provider
          :failure/vendor :anthropic
          :dependency/class :rate-limit
          :dependency/retryability :retryable
          :failure/message "rate limit"}
         overrides))

(defn- ^{:stratum 0} counting-hook
  "A degradation hook that counts its calls in `counter`."
  [counter]
  (fn [_signal] (swap! counter inc)))

(defn- ^{:stratum 0} one-completed-workflow
  "Metrics as the meta loop holds them after one completed run with no
   gate events: the agent's meta.sli-feed/process-event gives one
   :workflow-metrics entry for its :workflow/completed event."
  []
  {:workflow-metrics [{:status :completed :timestamp (java.util.Date.)}]})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} compute-cycle-leaves-out-slis-with-no-observations
  ;; Only a workflow outcome is recorded, as after a run with no gate events. Read as 0.0,
  ;; the SLIs with no observations would exhaust the critical budgets of
  ;; SLI-3 and SLI-5 and send the manager to safe-mode, calling its hook.
  (let [event-stream (stream/create-event-stream {:sinks []})
        engine (rel/create-engine event-stream)
        stops (atom 0)
        manager (rel/create-degradation-manager event-stream
                                                {:before-safe-mode! (counting-hook stops)})
        result (rel/compute-cycle! engine (one-completed-workflow))]
    (is (= [:SLI-1] (distinct (map :sli/name (:slis result)))))
    (is (empty? (:breaches result)))
    (is (= :nominal (:recommendation result)))
    (is (= :nominal (rel/evaluate-degradation! manager (:budgets result))))
    (is (zero? @stops) "the stop hook is not called")))

(deftest ^{:stratum 1} compute-cycle-emits-dependency-health-updated-events
  (let [event-stream (stream/create-event-stream {:sinks []})
        engine (rel/create-engine event-stream {:tiers []})
        result (rel/compute-cycle! engine {:dependency/incidents [(dependency-failure {})]})
        events (:events @event-stream)
        dependency-events (filter #(= :dependency/health-updated (:event/type %)) events)
        dependency-event (first dependency-events)]
    (is (= :degraded (:recommendation result)))
    (is (= :degraded (get-in result [:dependency-health :anthropic :dependency/status])))
    (is (= 1 (count dependency-events)))
    (is (= :anthropic (:dependency/id dependency-event)))
    (is (= :degraded (:dependency/status dependency-event)))))

(deftest ^{:stratum 1} compute-cycle-emits-dependency-recovered-events
  (let [event-stream (stream/create-event-stream {:sinks []})
        engine (rel/create-engine event-stream {:tiers []})]
    (rel/compute-cycle! engine {:dependency/incidents (repeat 3 (dependency-failure {:dependency/class :outage}))})
    (rel/compute-cycle! engine {:dependency/recoveries [{:dependency/id :anthropic
                                                         :failure/source :external-provider
                                                         :failure/vendor :anthropic}]})
    (let [events (:events @event-stream)
          recovered-events (filter #(= :dependency/recovered (:event/type %)) events)
          recovered-event (last recovered-events)]
      (is (= 1 (count recovered-events)))
      (is (= :healthy (:dependency/status recovered-event)))
      (is (= :unavailable (:dependency/previous-status recovered-event))))))
