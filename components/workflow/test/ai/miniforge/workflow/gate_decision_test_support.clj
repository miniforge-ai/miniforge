;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.gate-decision-test-support
  "One gated phase step through the real lifecycle and gate validation, with the
   DAG handoff and machine transition observed instead of run."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.execution-dag :as dag]
            [ai.miniforge.workflow.execution-step :as step]
            [ai.miniforge.workflow.execution-transition :as transition]
            [clojure.test :refer [is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} output {:review/decision :approved})

(defn ^{:stratum 0} context [stream]
  (cond-> {:execution/id (random-uuid) :execution/status :running
           :execution/errors [] :execution/phase-results {}
           :execution/response-chain (response/create :gate-decision-test)}
    stream (assoc :event-stream stream)))

(defn ^{:stratum 0} legacy-stream
  "A legacy stream whose one durable sink stands in for the file sink and
   always writes, so a gate decision published to it is acknowledged."
  []
  (events/create-event-stream {:sinks [(events/durable-sink (fn [_event] nil))]}))

(defn ^{:stratum 0} sinkless-legacy-stream
  "A legacy stream with no durable sink: it cannot acknowledge a decision."
  []
  (events/create-event-stream {:sinks []}))

(defn ^{:stratum 0} failing-legacy-stream
  "A legacy stream whose durable sink fails every write, as the file sink
   does when the disk is full."
  []
  (events/create-event-stream
   {:sinks [(events/durable-sink (fn [_event] (throw (ex-info "disk full" {}))))]}))

(defn ^{:stratum 0} decisions [stream]
  (filterv #(= :gate/decision (:event/type %)) (events/get-events stream)))

(defn ^{:stratum 0} step-and-flag
  "Run `step!` and return [its result, whether the thread was interrupted
   after it]. The flag is cleared even when `step!` throws, so it never
   reaches later tests; read it before any assertion, since clojure.test can
   consume a pending flag."
  [step!]
  (try [(step!) (Thread/interrupted)]
       (finally (Thread/interrupted))))

(defn ^{:stratum 0} interrupt-then
  "Interrupt the thread, then run `step!`."
  [step!]
  (.interrupt (Thread/currentThread))
  (step!))

(defn ^{:stratum 0} refusal-data
  "The anomaly data of a gated step's last execution error."
  [[result _calls]]
  (-> result :execution/errors last :anomaly :anomaly/data))

(defn- ^{:stratum 0} failed [ctx] (assoc ctx :execution/status :failed))

(defn- ^{:stratum 0} completed [ctx] (assoc ctx :execution/status :completed))

(defn- ^{:stratum 0} dag-handoff [calls takes-over? context & _args]
  (swap! calls conj :dag)
  (when takes-over? (assoc context :dag/took-over true)))

(defn- ^{:stratum 0} transitioned [calls context & _args]
  (swap! calls conj :transition)
  (assoc context :execution/transitioned true))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} enter-review [ctx]
  (assoc ctx :phase {:name :review :status :completed :started-at 0
                     :result {:status :success :output output}}))

(def ^{:stratum 1} ports {:merge-metrics merge :fail failed :complete completed})

(defn ^{:stratum 1} assert-refused
  "Assert that a gated step, [result calls], refused its boundary: failed,
   neither the DAG handoff nor the transition ran, and the phase recorded
   failed with its output kept."
  [[result calls] scenario]
  (let [error (last (:execution/errors result))
        recorded (get-in result [:execution/phase-results :review])]
    (testing scenario
      (is (= :failed (:execution/status result)))
      (is (empty? calls) "neither the DAG handoff nor the machine transition ran")
      (is (= :gate-decision (:boundary error)))
      (is (= :review (:phase error)))
      (is (anomaly/any-anomaly? (:anomaly error)))
      (is (= :failed (:status recorded)) "recorded failed, so a resume re-runs the phase")
      (is (= output (get-in recorded [:result :output])) "phase output kept")
      (is (some #(= :gate/decision-unacknowledged (:code %)) (:phase/gate-errors recorded))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} interceptor [gates]
  {:config {:phase :review :gates gates} :enter enter-review})

(defn ^{:stratum 2} execute
  "Return [context calls], where calls records the DAG handoff and the machine
   transition in the order they ran. When dag-takes-over? the handoff returns
   the context, as a plan whose tasks the DAG executor accepted does."
  [selected ctx dag-takes-over?]
  (let [calls (atom [])]
    (with-redefs [dag/try-dag-execution (partial dag-handoff calls dag-takes-over?)
                  transition/apply-phase-transition (partial transitioned calls)]
      [(step/execute-selected [selected] ctx {} selected ports) @calls])))

(comment
  (execute (interceptor [:review-approved]) (context (legacy-stream)) false))
