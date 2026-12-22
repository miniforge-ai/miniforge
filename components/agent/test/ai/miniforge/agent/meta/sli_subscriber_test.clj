;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.sli-subscriber-test
  "Tests for sli-subscriber: a run's events reach the metrics store as
   sli-feed entries.

   Layer 0: constants
   Layer 1: the stream and reducer-step helpers; the unsubscribe test
   Layer 2: tests that use the helpers"
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.meta.sli-feed :as sli-feed]
   [ai.miniforge.agent.meta.sli-fixtures :as fx]
   [ai.miniforge.agent.meta.sli-subscriber :as sut]
   [ai.miniforge.event-stream.interface.stream :as es])
  (:import
   (java.util.concurrent CountDownLatch TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^:private ^{:stratum 0} concurrent-deliveries
  "How many copies of one event the race test delivers at once."
  2)

(def ^:private ^{:stratum 0} rendezvous-ms
  "How long each of the race test's first reducer steps waits for the others."
  5000)

(def ^:private ^{:stratum 0} configured-windows
  "SLI windows the tests subscribe with; the store keeps entries for the
   longer, :7d."
  [:1h :7d])

(def ^:private ^{:stratum 0} expired-age-ms
  "Eight days: older than the longest configured window, :7d."
  (* 8 24 60 60 1000))

(def ^:private ^{:stratum 0} kept-age-ms
  "One day: older than :1h but inside :7d, so only the longest window keeps it."
  (* 24 60 60 1000))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} subscribed
  "[stream store]: an in-memory stream with the subscriber registered as
   ::run, and its store atom holding initial-store."
  [initial-store]
  (let [stream (es/create-event-stream {:sinks []})
        store  (atom initial-store)]
    (sut/subscribe-to-run! stream store ::run configured-windows)
    [stream store]))

(deftest ^{:stratum 1} unsubscribe-test
  (testing "subscribe-to-run! returns the id that es/unsubscribe! takes"
    (let [stream (es/create-event-stream {:sinks []})
          store  (atom {})]
      (is (= ::run (sut/subscribe-to-run! stream store ::run configured-windows)))
      (es/unsubscribe! stream ::run)
      (es/publish! stream (fx/workflow-event :workflow/completed "wf-1"))
      (is (= {} @store)))))

(defn- ^{:stratum 1} rendezvous-step
  "STEP applied to STATE and EV, except that the first `concurrent-deliveries`
   calls each wait for the others before returning, so events delivered at
   once all step from the same state. Later calls return at once."
  [step ^CountDownLatch latch state ev]
  (let [result (step state ev)]
    (.countDown latch)
    (.await latch rendezvous-ms TimeUnit/MILLISECONDS)
    result))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} workflow-outcome-test
  (testing "a terminal workflow event lands under its entry type"
    (let [[stream store] (subscribed {})
          ts             (java.util.Date.)]
      (es/publish! stream (fx/workflow-event :workflow/completed "wf-1" :event/timestamp ts))
      (es/publish! stream (fx/workflow-event :workflow/failed "wf-2"
                                             :failure/class :failure.class/timeout
                                             :event/timestamp ts))
      (is (= [{:status :completed :timestamp ts} {:status :failed :timestamp ts}]
             (:workflow-metrics @store)))
      (is (= [{:failure/class :failure.class/timeout :timestamp ts}]
             (:failure-events @store))))))

(deftest ^{:stratum 2} state-carries-across-events-test
  (testing "the phase from :workflow/phase-started and a gate's first attempt carry to later events"
    (let [[stream store] (subscribed {})]
      (es/publish! stream (fx/workflow-event :workflow/phase-started "wf-1"
                                             :workflow/phase :implement))
      (es/publish! stream (fx/workflow-event :gate/failed "wf-1" :gate/id :lint))
      (es/publish! stream (fx/workflow-event :gate/passed "wf-1"
                                             :gate/id :lint :workflow/phase :implement))
      (is (= [{:gate :lint :passed? false}]
             (mapv #(select-keys % [:gate :passed?]) (:gate-metrics @store)))))))

(deftest ^{:stratum 2} store-keys-kept-test
  (testing "entries append to the store's existing vectors; an event with no entries leaves it as it was"
    (let [initial        {:workflow-metrics [] :phase-metrics []}
          [stream store] (subscribed initial)]
      (es/publish! stream (fx/workflow-event :workflow/cancelled "wf-1"))
      (is (= initial @store))
      (es/publish! stream (fx/workflow-event :workflow/completed "wf-1"))
      (is (= #{:workflow-metrics :phase-metrics} (set (keys @store))))
      (is (= 1 (count (:workflow-metrics @store))))
      (is (= [] (:phase-metrics @store))))))

(deftest ^{:stratum 2} expired-entries-dropped-test
  (testing "the next entry drops the entries older than the longest window from its vector"
    (let [now            (System/currentTimeMillis)
          expired        {:status :completed :timestamp (java.util.Date. (- now expired-age-ms))}
          kept           {:status :failed :timestamp (java.util.Date. (- now kept-age-ms))}
          [stream store] (subscribed {:workflow-metrics [expired kept]})
          ts             (java.util.Date.)]
      (es/publish! stream (fx/workflow-event :workflow/completed "wf-1" :event/timestamp ts))
      (is (= [kept {:status :completed :timestamp ts}]
             (:workflow-metrics @store))))))

(deftest ^{:stratum 2} expired-entries-dropped-from-every-vector-test
  (testing "given a failure event older than the longest window → a completed run's entry drops it, so diagnosis no longer counts it"
    (let [expired        {:failure/class :failure.class/timeout
                          :timestamp (java.util.Date. (- (System/currentTimeMillis) expired-age-ms))}
          [stream store] (subscribed {:workflow-metrics [] :failure-events [expired]})]
      (es/publish! stream (fx/workflow-event :workflow/completed "wf-1"))
      (is (= [:completed] (map :status (:workflow-metrics @store))))
      (is (= [] (:failure-events @store))))))

(deftest ^{:stratum 2} concurrent-delivery-test
  (testing "copies of one gate's first evaluation delivered at once give one :gate-metrics entry"
    (let [latch (CountDownLatch. concurrent-deliveries)
          step  sli-feed/process-event]
      (with-redefs [sli-feed/process-event (partial rendezvous-step step latch)]
        (let [[stream store] (subscribed {})
              gate           (fx/workflow-event :gate/passed "wf-1"
                                                :gate/id :lint :workflow/phase :implement)
              publishes      (doall (repeatedly concurrent-deliveries
                                                #(future (es/publish! stream gate))))]
          (run! deref publishes)
          (is (= 1 (count (:gate-metrics @store)))))))))
