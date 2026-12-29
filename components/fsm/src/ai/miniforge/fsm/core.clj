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
(ns ai.miniforge.fsm.core
  "Core FSM implementation wrapping clj-statecharts.

   Provides a thin wrapper around clj-statecharts with miniforge conventions:
   - Data-driven machine definitions
   - Integration with response chains for action results
   - Guards that can inspect execution context

   Machine definition format:
   {:fsm/id       :workflow
    :fsm/initial  :idle
    :fsm/context  {}
    :fsm/states
    {:idle     {:on {:start :running}}
     :running  {:on {:complete :completed
                     :fail     :failed}}
     :completed {:type :final}
     :failed    {:type :final}}}"
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [statecharts.core :as sc]))

;------------------------------------------------------------------------------ Layer 0

;; Internal helpers
(defn ^{:stratum 0} compile-transitions
  "Compile transition definitions.

   Supports shorthand and full forms:
   - :event :target           -> simple transition
   - :event {:target :state}  -> full form
   - :event {:target :state :guard fn :actions [...]} -> with guard/actions"
  [transitions]
  (reduce-kv
   (fn [acc event target-or-config]
     (assoc acc event
            (if (keyword? target-or-config)
              {:target target-or-config}
              target-or-config)))
   {}
   transitions))

;; Machine definition
(defn ^{:stratum 0} extract-final-states
  "Extract the set of states marked as :type :final."
  [states]
  (into #{}
        (comp (filter (fn [[_ v]] (= :final (:type v))))
              (map first))
        states))

;; State operations
(defn ^{:stratum 0} initialize
  "Initialize a state machine, returning the initial state.

   Arguments:
     machine - Compiled machine definition

   Returns:
     Initial state map with :_state and context."
  [machine]
  (sc/initialize machine))

(defn- ^{:stratum 0} event-map
  [event]
  (if (keyword? event)
    {:type event}
    event))

(defn- ^{:stratum 0} unknown-event-message
  [state event-map]
  (str "FSM unknown event " (pr-str (:type event-map))
       " at state " (pr-str (get state :_state state))))

(defn- ^{:stratum 0} unknown-event-data
  [state event-map]
  {:anomaly/category :anomalies/fsm-unknown-event
   :fsm/state state
   :fsm/event event-map})

(defn ^{:stratum 0} current-state
  "Get the current state value from a state map.

   Arguments:
     state - State map from initialize or transition

   Returns:
     Current state keyword."
  [state]
  (:_state state))

(defn ^{:stratum 0} context
  "Get the context from a state map.

   Arguments:
     state - State map

   Returns:
     Context map (everything except internal state keys)."
  [state]
  (dissoc state :_state))

(defn ^{:stratum 0} all-guards
  "Combine multiple guards with AND logic.

   Arguments:
     guards - Sequence of guard functions

   Returns:
     Combined guard that passes only if all pass."
  [& guards]
  (fn [state event]
    (every? #(% state event) guards)))

(defn ^{:stratum 0} any-guard
  "Combine multiple guards with OR logic.

   Arguments:
     guards - Sequence of guard functions

   Returns:
     Combined guard that passes if any pass."
  [& guards]
  (fn [state event]
    (some #(% state event) guards)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} compile-state
  "Compile a state definition to clj-statecharts format.

   Supports:
   - :on - Event/transition map
   - :entry - Entry actions
   - :exit - Exit actions
   - :type - :final for terminal states (tracked separately, not passed to clj-statecharts)"
  [state-def]
  (let [{:keys [on entry exit]} state-def]
    ;; Note: :type :final is handled separately - clj-statecharts doesn't support it
    (cond-> {}
      on    (assoc :on (compile-transitions on))
      entry (assoc :entry entry)
      exit  (assoc :exit exit))))

(defn- ^{:stratum 1} statechart-transition-result
  "Boundary wrapper around clj-statecharts transition, returning a canonical
   unknown-event anomaly while preserving unexpected statechart failures as
   exceptions."
  [machine state event-map]
  (try
    (sc/transition machine state event-map)
    (catch clojure.lang.ExceptionInfo e
      (if (re-find #"got unknown event" (ex-message e))
        (with-meta
          (anomaly/sub-anomaly :invalid-input
                               :anomalies/fsm-unknown-event
                               (unknown-event-message state event-map)
                               (unknown-event-data state event-map))
          {:cause e})
        (throw e)))))

(defn ^{:stratum 1} in-state?
  "Check if the machine is in a specific state.

   Arguments:
     state    - State map
     state-id - State keyword to check

   Returns:
     Boolean."
  [state state-id]
  (= state-id (current-state state)))

(defn ^{:stratum 1} final?
  "Check if the current state is a final state.

   Arguments:
     machine - Compiled machine definition
     state   - Current state map

   Returns:
     Boolean."
  [machine state]
  (let [current (current-state state)
        final-states (:miniforge/final-states machine #{})]
    (contains? final-states current)))

;; Context manipulation
(defn ^{:stratum 1} assign
  "Create an action that assigns values to context.

   Arguments:
     assignments - Map of context keys to values or functions
                   Functions receive (context, event) and return new value

   Returns:
     Action function for use in :entry/:exit/:actions."
  [assignments]
  (fn [state event]
    (reduce-kv
     (fn [s k v]
       (assoc s k (if (fn? v)
                    (v (context s) event)
                    v)))
     state
     assignments)))

(defn ^{:stratum 1} update-context
  "Update context in a state map.

   Arguments:
     state - Current state map
     f     - Function to apply to context
     args  - Additional args to f

   Returns:
     Updated state map."
  [state f & args]
  (let [ctx (context state)
        new-ctx (apply f ctx args)]
    (merge state new-ctx)))

;; Guard helpers
(defn ^{:stratum 1} guard
  "Create a guard function from a predicate.

   Arguments:
     pred - Predicate fn (context, event) -> boolean

   Returns:
     Guard function for use in transitions."
  [pred]
  (fn [state event]
    (pred (context state) event)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} define-machine
  "Create a state machine definition from miniforge config.

   Arguments:
     config - Machine configuration map with:
       :fsm/id       - Machine identifier
       :fsm/initial  - Initial state keyword
       :fsm/context  - Initial context data
       :fsm/states   - State definitions map

   Returns:
     Compiled state machine definition with :miniforge/final-states metadata."
  [{:fsm/keys [id initial context states]}]
  (let [final-states (extract-final-states states)
        machine (sc/machine
                 {:id      id
                  :initial initial
                  :context (or context {})
                  :states  (reduce-kv
                            (fn [acc state-id state-def]
                              (assoc acc state-id (compile-state state-def)))
                            {}
                            states)})]
    ;; Attach final states as metadata
    (assoc machine :miniforge/final-states final-states)))

(defn ^{:stratum 2} transition-result
  "Transition the machine given an event, returning the new state or a
   canonical anomaly for a state-local unknown event.

   Unexpected `ExceptionInfo` failures are rethrown as-is so this public API
   never returns a Throwable where callers expect state-or-anomaly data."
  [machine state event]
  (statechart-transition-result machine state (event-map event)))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} transition
  "Boundary wrapper around the anomaly-returning `transition-result`.

   Transition the machine given an event.

   Arguments:
     machine - Compiled machine definition
     state   - Current state
     event   - Event keyword or {:type :event-type :data ...}

   Returns the new state after transition.

   An event the current state does not handle is NOT silently ignored: it
   throws a typed `:anomalies/fsm-unknown-event` ex-info (carrying the state +
   event) rather than returning the state unchanged. A silent no-op here was a
   load-bearing source of 'machine seemed stuck' / 'workflow advanced wrongly'
   mysteries (Fable review §2.2). An unknown event is either a programming
   error or an ignore that MUST be declared in the machine — both should be
   loud. Callers that legitimately tolerate it catch this category."
  [machine state event]
  (let [result (transition-result machine state event)]
    (if (anomaly/anomaly? result)
      (throw (ex-info (:anomaly/message result)
                      (:anomaly/data result)
                      (:cause (meta result))))
      result)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Define a simple workflow machine
  (def workflow-machine
    (define-machine
      {:fsm/id :workflow
       :fsm/initial :idle
       :fsm/context {:phase-index 0}
       :fsm/states
       {:idle      {:on {:start :running}}
        :running   {:on {:phase-complete {:target :running
                                          :actions [(assign {:phase-index inc})]}
                         :complete :completed
                         :fail :failed}}
        :completed {:type :final}
        :failed    {:type :final}}}))

  ;; Use the machine
  (def s0 (initialize workflow-machine))
  (current-state s0) ;; => :idle

  (def s1 (transition workflow-machine s0 :start))
  (current-state s1) ;; => :running

  (def s2 (transition workflow-machine s1 :phase-complete))
  (current-state s2) ;; => :running
  (context s2)       ;; => {:phase-index 1}

  (def s3 (transition workflow-machine s2 :complete))
  (current-state s3)                    ;; => :completed
  (final? workflow-machine s3)          ;; => true

  :leave-this-here)
