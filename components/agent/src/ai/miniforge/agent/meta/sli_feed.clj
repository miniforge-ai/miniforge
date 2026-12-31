;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.sli-feed
  "Translate a run's events into metrics-store entries for the SLIs those
   events carry (N1 §5.5.2):

   - SLI-1: :workflow/completed and :workflow/failed with :failure/class
     each give a :workflow-metrics entry. A cancellation gives none
     (N3 §3.21), nor does a :workflow/failed without a class: only an
     interrupted run publishes one.
   - SLI-6: that :workflow/failed also gives a :failure-events entry.
   - SLI-4: the first :gate/passed or :gate/failed for a workflow id, phase
     and gate id gives a :gate-metrics entry; later evaluations of that gate
     in that phase give none. The phase is the event's :workflow/phase
     (N3 §3.9); for an event without one, it is the phase of the workflow
     id's latest :workflow/phase-started.

   A classified failure may also carry one dependency incident. A
   verified backend probe supplies a separate recovery input. A projected
   health event or a successful workflow supplies neither.

   `process-event` is a pure reducer step: no atom, no event stream.

   Layer 0: entry and state helpers; the phase-started translator
   Layer 1: the other event translators
   Layer 2: process-event"
  (:require [ai.miniforge.agent.meta.dependency-feed :as dependency]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} initial-state
  "An empty reducer state:
     :current-phase — {workflow-id phase}
     :gate-attempts — #{[workflow-id phase gate-id]} already counted
     :failed-events — ids of failed events already counted, once seen"
  []
  {:current-phase {}
   :gate-attempts #{}})

(defn- ^{:stratum 0} feed-entry
  "One metrics-store entry of ENTRY-TYPE holding BODY."
  [entry-type body]
  {:entry-type entry-type :entry body})

(defn- ^{:stratum 0} first-attempt?
  "True when STATE has not yet counted the gate ATTEMPT,
   [workflow-id phase gate-id]."
  [state attempt]
  (not (contains? (:gate-attempts state) attempt)))

(defn- ^{:stratum 0} translate-phase-started
  "Record the workflow id's current phase, for its gate events; no entry."
  [state event]
  [(assoc-in state [:current-phase (:workflow/id event)] (:workflow/phase event)) nil])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} translate-completed
  "SLI-1: a completed run."
  [state event]
  [state [(feed-entry :workflow-metrics
                      {:status :completed :timestamp (:event/timestamp event)})]])

(defn- ^{:stratum 1} translate-failed
  "SLI-1 and SLI-6 for a failure that names its class; none for one without."
  [state event]
  (let [ts (:event/timestamp event)
        id (:event/id event)
        failure-class (:failure/class event)
        incident (dependency/incident event)]
    (if (or (not failure-class) (contains? (:failed-events state) id))
      [state nil]
      [(cond-> state id (update :failed-events (fnil conj #{}) id))
       (cond-> [(feed-entry :workflow-metrics {:status :failed :timestamp ts})
                (feed-entry :failure-events {:failure/class failure-class :timestamp ts})]
         incident (conj (feed-entry :dependency/incidents incident)))])))

(defn ^{:stratum 1} verified-probe
  "A host probe succeeded. Its id identifies this delivery during acknowledgement."
  [vendor id started-at completed-at]
  (feed-entry :dependency/recoveries
              {:dependency/id vendor :dependency/recovered-at completed-at
               :dependency/probe-started-at started-at
               :event/id id :timestamp completed-at}))

(defn- ^{:stratum 1} translate-gate
  "SLI-4: an entry for the first evaluation of a gate in a phase of a
   workflow id, none for a later one. The phase is EVENT's :workflow/phase,
   or the workflow id's current phase when EVENT has none."
  [state event passed?]
  (let [workflow-id (:workflow/id event)
        gate-id     (:gate/id event)
        phase       (or (:workflow/phase event)
                        (get-in state [:current-phase workflow-id]))
        attempt     [workflow-id phase gate-id]]
    (if (first-attempt? state attempt)
      [(update state :gate-attempts conj attempt)
       [(feed-entry :gate-metrics
                    {:gate gate-id :passed? passed? :timestamp (:event/timestamp event)})]]
      [state nil])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} process-event
  "One reducer step: STATE (from `initial-state` or a prior step) and EVENT
   to [new-state entries], where entries is nil when EVENT gives none and
   otherwise a vector of {:entry-type :entry}. Each entry's :timestamp is
   EVENT's :event/timestamp."
  [state event]
  (case (:event/type event)
    :workflow/completed     (translate-completed state event)
    :workflow/failed        (translate-failed state event)
    :workflow/phase-started (translate-phase-started state event)
    :gate/passed            (translate-gate state event true)
    :gate/failed            (translate-gate state event false)
    [state nil]))

(comment ::sli-feed)
