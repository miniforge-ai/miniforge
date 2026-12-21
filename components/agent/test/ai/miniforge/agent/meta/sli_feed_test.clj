;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.sli-feed-test
  "Unit tests for the pure event→SLI-feed-entry reducer.

   Layer 0: Test helpers
   Layer 1: phase-step; tests that call only helpers or sli-feed directly
   Layer 2: Tests that call phase-step"
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.meta.sli-feed :as sli-feed]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} workflow-event
  "An event of event-type for workflow-id; extra overrides any field."
  [event-type workflow-id & {:as extra}]
  (merge {:event/type event-type :event/timestamp (java.util.Date.)
          :workflow/id workflow-id}
         extra))

(defn- ^{:stratum 0} gate-event
  "A gate evaluation of gate-id for workflow-id; extra overrides any field."
  [event-type workflow-id gate-id & {:as extra}]
  (merge {:event/type event-type :event/timestamp (java.util.Date.)
          :workflow/id workflow-id :gate/id gate-id}
         extra))

(defn- ^{:stratum 0} entry-of-type
  "The :entry of the first entry with entry-type, or nil."
  [entry-type entries]
  (->> entries (filter #(= entry-type (:entry-type %))) first :entry))

(defn- ^{:stratum 0} entry-types
  "The set of :entry-type keywords in entries."
  [entries]
  (set (map :entry-type entries)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} phase-step
  "The state after a :workflow/phase-started event for workflow-id and phase."
  [state workflow-id phase]
  (first (sli-feed/process-event
          state
          (workflow-event :workflow/phase-started workflow-id :workflow/phase phase))))

(deftest ^{:stratum 1} sli-1-completed-test
  (testing ":workflow/completed gives one :workflow-metrics entry and leaves the state unchanged"
    (let [ts (java.util.Date.)
          [state entries] (sli-feed/process-event
                           (sli-feed/initial-state)
                           (workflow-event :workflow/completed "wf-1" :event/timestamp ts))]
      (is (= [{:entry-type :workflow-metrics
               :entry {:status :completed :timestamp ts}}]
             entries))
      (is (= (sli-feed/initial-state) state)))))

(deftest ^{:stratum 1} sli-1-failed-without-class-test
  (testing ":workflow/failed without :failure/class gives only a :workflow-metrics entry"
    (let [[_ entries] (sli-feed/process-event (sli-feed/initial-state)
                                              (workflow-event :workflow/failed "wf-1"))]
      (is (= #{:workflow-metrics} (entry-types entries)))
      (is (= :failed (:status (entry-of-type :workflow-metrics entries)))))))

(deftest ^{:stratum 1} sli-6-with-class-test
  (testing ":workflow/failed with :failure/class also gives a :failure-events entry"
    (let [ts (java.util.Date.)
          [_ entries] (sli-feed/process-event
                       (sli-feed/initial-state)
                       (workflow-event :workflow/failed "wf-1"
                                       :failure/class :failure.class/timeout
                                       :event/timestamp ts))]
      (is (= #{:workflow-metrics :failure-events} (entry-types entries)))
      (is (= :failed (:status (entry-of-type :workflow-metrics entries))))
      (is (= {:failure/class :failure.class/timeout :timestamp ts}
             (entry-of-type :failure-events entries))))))

(deftest ^{:stratum 1} events-without-entries-test
  (testing "a cancellation is not counted (N3 §3.21)"
    (is (nil? (second (sli-feed/process-event (sli-feed/initial-state)
                                              (workflow-event :workflow/cancelled "wf-1"))))))
  (testing "a phase start gives no entry"
    (is (nil? (second (sli-feed/process-event
                       (sli-feed/initial-state)
                       (workflow-event :workflow/phase-started "wf-1" :workflow/phase :verify))))))
  (testing "an unknown event gives no entry and leaves the state unchanged"
    (let [state (sli-feed/initial-state)]
      (is (= [state nil]
             (sli-feed/process-event state (workflow-event :some/unknown "wf-1")))))))

(deftest ^{:stratum 1} sli-4-gate-without-prior-phase-test
  (testing "a gate event before any phase start is counted once"
    (let [event (gate-event :gate/passed "wf-99" :lint)
          [state entries] (sli-feed/process-event (sli-feed/initial-state) event)]
      (is (some? (entry-of-type :gate-metrics entries)))
      (is (nil? (second (sli-feed/process-event state event)))))))

(deftest ^{:stratum 1} sli-4-event-phase-test
  (testing "a gate event's own :workflow/phase keys it, with no phase start"
    (let [[s1 e-impl]   (sli-feed/process-event
                         (sli-feed/initial-state)
                         (gate-event :gate/passed "wf-1" :lint :workflow/phase :implement))
          [_ e-verify]  (sli-feed/process-event
                         s1 (gate-event :gate/passed "wf-1" :lint :workflow/phase :verify))]
      (is (some? (entry-of-type :gate-metrics e-impl)))
      (is (some? (entry-of-type :gate-metrics e-verify))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} sli-4-first-attempt-test
  (testing "the first evaluation of a gate in a phase gives a :gate-metrics entry"
    (let [ts    (java.util.Date.)
          state (phase-step (sli-feed/initial-state) "wf-1" :implement)
          entry (fn [event] (entry-of-type :gate-metrics
                                           (second (sli-feed/process-event state event))))]
      (is (= {:gate :lint :passed? true :timestamp ts}
             (entry (gate-event :gate/passed "wf-1" :lint :event/timestamp ts))))
      (is (false? (:passed? (entry (gate-event :gate/failed "wf-1" :security)))))))
  (testing "a passing retry after a failed first evaluation gives none"
    (let [state0           (phase-step (sli-feed/initial-state) "wf-1" :implement)
          [state1 failed]  (sli-feed/process-event state0 (gate-event :gate/failed "wf-1" :lint))
          [_ retry]        (sli-feed/process-event state1 (gate-event :gate/passed "wf-1" :lint))]
      (is (false? (:passed? (entry-of-type :gate-metrics failed))))
      (is (nil? retry)))))

(deftest ^{:stratum 2} sli-4-same-gate-different-phases-test
  (testing "the same gate in :implement and :verify gives one entry each"
    (let [s1           (phase-step (sli-feed/initial-state) "wf-1" :implement)
          [s2 e-impl]  (sli-feed/process-event s1 (gate-event :gate/passed "wf-1" :lint))
          s3           (phase-step s2 "wf-1" :verify)
          [_ e-verify] (sli-feed/process-event s3 (gate-event :gate/passed "wf-1" :lint))]
      (is (some? (entry-of-type :gate-metrics e-impl)))
      (is (some? (entry-of-type :gate-metrics e-verify))))))

(deftest ^{:stratum 2} sli-4-event-phase-over-tracked-test
  (testing "an event's own phase wins over the tracked phase it differs from"
    (let [s1           (phase-step (sli-feed/initial-state) "wf-1" :implement)
          [s2 tracked] (sli-feed/process-event s1 (gate-event :gate/passed "wf-1" :lint))
          [_ explicit] (sli-feed/process-event
                        s2 (gate-event :gate/passed "wf-1" :lint :workflow/phase :verify))]
      (is (some? (entry-of-type :gate-metrics tracked)))
      (is (some? (entry-of-type :gate-metrics explicit))))))

(deftest ^{:stratum 2} sli-4-different-workflow-ids-test
  (testing "each workflow id keeps its own phase and its own first evaluations"
    (let [s1           (phase-step (sli-feed/initial-state) "wf-A" :verify)
          [s2 a-first] (sli-feed/process-event s1 (gate-event :gate/passed "wf-A" :lint))
          s3           (phase-step s2 "wf-B" :implement)
          [s4 a-retry] (sli-feed/process-event s3 (gate-event :gate/passed "wf-A" :lint))
          s5           (phase-step s4 "wf-B" :verify)
          [_ b-first]  (sli-feed/process-event s5 (gate-event :gate/passed "wf-B" :lint))]
      (is (some? (entry-of-type :gate-metrics a-first)))
      (is (nil? a-retry))
      (is (some? (entry-of-type :gate-metrics b-first))))))
