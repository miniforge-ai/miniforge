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
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.loop-test
  "Integration test for the meta-agent loop.

   Tests the full closed-loop cycle: reliability → diagnosis → improvement.

   Layer 0: Test factories and expected values
   Layer 1: Run-stream helpers; cycle tests
   Layer 2: Run-stream tests"
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.meta.loop :as meta-loop]
   [ai.miniforge.agent.meta.sli-fixtures :as fx]
   [ai.miniforge.reliability.interface :as rel]
   [ai.miniforge.improvement.interface :as imp]
   [ai.miniforge.event-stream.interface.stream :as stream]))

;------------------------------------------------------------------------------ Layer 0

;; Test factories
(defn- ^{:stratum 0} make-stream []
  (stream/create-event-stream {:sinks []}))

(defn- ^{:stratum 0} make-workflow-metrics
  "Create workflow metrics with the given statuses."
  [statuses]
  (let [ts (java.util.Date.)]
    (mapv (fn [s] {:status s :timestamp ts}) statuses)))

(defn- ^{:stratum 0} make-failure-events
  "Create n failure events of the given class."
  [failure-class n]
  (let [ts (java.util.Date.)]
    (vec (repeat n {:failure/class failure-class :timestamp ts}))))

(defn- ^{:stratum 0} make-phase-metrics
  "Create phase metrics with given iterations."
  [phase iterations-list]
  (let [ts (java.util.Date.)]
    (mapv (fn [iters] {:phase phase :iterations iters :timestamp ts
                       :success? (<= iters 3)})
          iterations-list)))

(defn- ^{:stratum 0} make-full-context
  "Create a fully wired meta-loop context."
  [stream]
  (meta-loop/create-meta-loop-context
   {:reliability-engine (rel/create-engine stream {:windows [:7d] :tiers [:standard]})
    :degradation-manager (rel/create-degradation-manager stream)
    :improvement-pipeline (imp/create-pipeline)
    :event-stream stream}))

(def ^{:stratum 0} ^:private stale-entry-age-ms
  "Two hours: older than an :1h window, inside a :7d one."
  (* 2 60 60 1000))

(def ^{:stratum 0} ^:private only-the-new-entry
  "The store's workflow entries when the stale one was dropped: the run's own."
  1)

(def ^{:stratum 0} ^:private stale-and-new-entries
  "The store's workflow entries when the stale one was kept beside the run's."
  2)

(def ^{:stratum 0} ^:private no-first-attempt-passed
  "SLI-4 when every gate's first evaluation in its phase failed."
  0.0)

(def ^{:stratum 0} ^:private half-of-first-attempts-passed
  "SLI-4 when one of two first evaluations passed."
  0.5)

(def ^{:stratum 0} ^:private every-first-attempt-passed
  "SLI-4 when every gate's first evaluation in its phase passed."
  1.0)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} gate-results-after
  "The gate entries in the store, and the SLI-4 value its reliability engine
   computes, after GATE-EVENTS are published on a run stream attached to a
   fresh context."
  [gate-events]
  (let [ctx        (meta-loop/create-meta-loop-context (make-stream))
        run-stream (make-stream)]
    (meta-loop/attach-run-stream! ctx run-stream ::run)
    (run! #(stream/publish! run-stream %) gate-events)
    (let [store @(:metrics-store ctx)
          slis  (:slis (rel/compute-cycle! (:reliability-engine ctx) store))]
      {:gate-entries (count (:gate-metrics store))
       :sli-4 (some #(when (= :SLI-4 (:sli/name %)) (:sli/value %)) slis)})))

(defn- ^{:stratum 1} workflow-entries-after-run-event
  "How many workflow entries the store of a context whose reliability
   engine computes WINDOWS holds after a run's completed event, when it
   already held one entry `stale-entry-age-ms` old."
  [windows]
  (let [ctx        (meta-loop/create-meta-loop-context (make-stream) {:reliability {:windows windows}})
        run-stream (make-stream)
        stale-at   (java.util.Date. (- (System/currentTimeMillis) stale-entry-age-ms))]
    (swap! (:metrics-store ctx) update :workflow-metrics conj {:status :completed :timestamp stale-at})
    (meta-loop/attach-run-stream! ctx run-stream ::run)
    (stream/publish! run-stream (fx/workflow-event :workflow/completed "wf-1"))
    (count (:workflow-metrics @(:metrics-store ctx)))))

(deftest ^{:stratum 1} meta-loop-cycle-test
  (testing "full meta-loop cycle with unhealthy metrics"
    (let [stream (make-stream)
          ctx (make-full-context stream)
          metrics {:workflow-metrics (make-workflow-metrics [:completed :failed :failed :completed])}
          result (meta-loop/run-meta-loop-cycle!
                  ctx metrics
                  {:failure-events (make-failure-events :failure.class/timeout 5)
                   :phase-metrics (make-phase-metrics :implement [5 4])})]

      (is (= 1 (:cycle-number result)))
      (is (map? (:reliability result)))
      (is (keyword? (:degradation-mode result)))
      (is (pos? (:signals result)))
      (is (pos? (:diagnoses result)))
      (is (pos? (:proposals result)))
      (is (pos? (count (imp/get-proposals (:improvement-pipeline ctx)))))
      (is (pos? (count (:events @stream)))))))

(deftest ^{:stratum 1} meta-loop-healthy-cycle-test
  (testing "healthy metrics produce fewer signals than unhealthy"
    (let [stream (make-stream)
          ctx (make-full-context stream)
          ts (java.util.Date.)
          healthy-metrics {:workflow-metrics (make-workflow-metrics (repeat 10 :completed))
                           :gate-metrics (vec (repeat 10 {:passed? true :timestamp ts}))
                           :tool-metrics (vec (repeat 10 {:success? true :timestamp ts}))}
          healthy-result (meta-loop/run-meta-loop-cycle!
                          ctx healthy-metrics
                          {:failure-events []
                           :phase-metrics (make-phase-metrics :implement (repeat 10 1))})

          unhealthy-stream (make-stream)
          unhealthy-ctx (make-full-context unhealthy-stream)
          unhealthy-result (meta-loop/run-meta-loop-cycle!
                            unhealthy-ctx
                            {:workflow-metrics (make-workflow-metrics [:failed :failed])}
                            {:failure-events (make-failure-events :failure.class/timeout 5)})]

      (is (<= (:signals healthy-result) (:signals unhealthy-result))))))

(deftest ^{:stratum 1} meta-loop-safe-mode-skips-proposals-test
  (testing "safe-mode skips proposal generation"
    (let [stream (make-stream)
          deg-mgr (rel/create-degradation-manager stream)
          _ (rel/enter-safe-mode! deg-mgr :emergency-stop "Test")
          ctx (meta-loop/create-meta-loop-context
               {:reliability-engine (rel/create-engine stream {:windows [:7d] :tiers [:critical]})
                :degradation-manager deg-mgr
                :improvement-pipeline (imp/create-pipeline)
                :event-stream stream})
          result (meta-loop/run-meta-loop-cycle!
                  ctx
                  {:workflow-metrics (make-workflow-metrics [:failed :failed])}
                  {:failure-events (make-failure-events :failure.class/timeout 5)})]

      (is (pos? (:signals result)))
      (is (zero? (:proposals result)))
      (is (= :safe-mode (:degradation-mode result))))))

(deftest ^{:stratum 1} meta-loop-increments-cycle-count-test
  (testing "cycle count increments across calls"
    (let [ctx (meta-loop/create-meta-loop-context {:event-stream (make-stream)})
          r1 (meta-loop/run-meta-loop-cycle! ctx {} {})
          r2 (meta-loop/run-meta-loop-cycle! ctx {} {})
          r3 (meta-loop/run-meta-loop-cycle! ctx {} {})]
      (is (= 1 (:cycle-number r1)))
      (is (= 2 (:cycle-number r2)))
      (is (= 3 (:cycle-number r3))))))

(deftest ^{:stratum 1} meta-loop-context-records-workflow-outcomes-test
  (testing "context metrics store accumulates workflow outcomes and failures"
    (let [ctx (meta-loop/create-meta-loop-context (make-stream))]
      (meta-loop/record-workflow-outcome! ctx #uuid "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa" :completed)
      (meta-loop/record-workflow-outcome! ctx
                                          #uuid "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
                                          :failed
                                          :failure.class/timeout)
      (let [metrics-store @(:metrics-store ctx)]
        (is (= 2 (count (:workflow-metrics metrics-store))))
        (is (= 1 (count (:failure-events metrics-store))))))))

(deftest ^{:stratum 1} run-stream-feeds-the-metrics-store-test
  (testing "given a run stream attached to the context → its terminal events land in the store and SLI-1 computes from them"
    (let [ctx        (meta-loop/create-meta-loop-context (make-stream))
          run-stream (make-stream)]
      (meta-loop/attach-run-stream! ctx run-stream ::run)
      (stream/publish! run-stream (fx/workflow-event :workflow/completed "wf-1"))
      (stream/publish! run-stream (fx/workflow-event :workflow/failed "wf-2"
                                                     :failure/class :failure.class/timeout))
      (let [store @(:metrics-store ctx)]
        (is (= [:completed :failed] (mapv :status (:workflow-metrics store))))
        (is (= [:failure.class/timeout] (mapv :failure/class (:failure-events store))))
        (is (some #{:SLI-1}
                  (map :sli/name (:slis (rel/compute-cycle! (:reliability-engine ctx) store)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} run-stream-keeps-entries-for-the-engines-longest-window-test
  (testing "given a two-hour-old entry → an :1h engine's store drops it at the next event, an :1h and :7d engine's store keeps it"
    (is (= only-the-new-entry (workflow-entries-after-run-event [:1h])))
    (is (= stale-and-new-entries (workflow-entries-after-run-event [:1h :7d])))))

(deftest ^{:stratum 2} run-stream-counts-each-gates-first-evaluation-in-a-phase-test
  (testing "given a gate that fails and then passes in one phase → one entry, and SLI-4 counts the failure"
    (is (= {:gate-entries 1 :sli-4 no-first-attempt-passed}
           (gate-results-after [(fx/gate-event :gate/failed "wf-1" :lint :workflow/phase :implement)
                                (fx/gate-event :gate/passed "wf-1" :lint :workflow/phase :implement)]))))
  (testing "given :lint passing in implement and failing its first evaluation in verify → two entries, half passed"
    (is (= {:gate-entries 2 :sli-4 half-of-first-attempts-passed}
           (gate-results-after [(fx/gate-event :gate/passed "wf-1" :lint :workflow/phase :implement)
                                (fx/gate-event :gate/failed "wf-1" :lint :workflow/phase :verify)
                                (fx/gate-event :gate/passed "wf-1" :lint :workflow/phase :verify)]))))
  (testing "given two workflow ids that each pass the same gate first → two entries, all passed"
    (is (= {:gate-entries 2 :sli-4 every-first-attempt-passed}
           (gate-results-after [(fx/gate-event :gate/passed "wf-1" :lint :workflow/phase :implement)
                                (fx/gate-event :gate/passed "wf-2" :lint :workflow/phase :implement)])))))
