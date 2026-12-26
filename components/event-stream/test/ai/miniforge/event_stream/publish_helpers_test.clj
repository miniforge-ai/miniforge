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
(ns ai.miniforge.event-stream.publish-helpers-test
  "Stratum-by-stratum tests for the helpers `publish!` composes. The
   Fence helpers are separate; legacy delivery helpers remain private.
   Each helper is single-purpose; the existing `publish!` integration
   coverage in `core_test.clj` and `quiesce_drain_test.clj` exercises
   them composed."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.event-stream.core :as core]
   [ai.miniforge.event-stream.publication-fence :as fence]
   [ai.miniforge.event-stream.sink-durability :as durability]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private workflow-quiesced?       fence/workflow-quiesced?)

(def ^{:stratum 0} ^:private rejection-result         fence/rejection-result)

(def ^{:stratum 0} ^:private rejection-if-quiesced    fence/rejection-if-quiesced)

(def ^{:stratum 0} ^:private try-acquire-in-flight!   fence/try-acquire-in-flight!)

(def ^{:stratum 0} ^:private with-in-flight           fence/with-in-flight)

(def ^{:stratum 0} ^:private quiesced-sentinel        #'fence/quiesced-sentinel)

(def ^{:stratum 0} ^:private record-event!            #'core/record-event!)

(def ^{:stratum 0} ^:private deliver-to-sink!       #'core/deliver-to-sink!)

(def ^{:stratum 0} ^:private deliver-to-sinks!      #'core/deliver-to-sinks!)

(def ^{:stratum 0} ^:private deliver-to-subscriber! #'core/deliver-to-subscriber!)

(def ^{:stratum 0} ^:private deliver-to-subscribers! #'core/deliver-to-subscribers!)

(defn- ^{:stratum 0} evt
  ([] (evt :test/event (random-uuid)))
  ([event-type wid]
   {:event/type event-type
    :event/id (random-uuid)
    :workflow/id wid
    :event/sequence-number 0
    :message "test"}))

;------------------------------------------------------------------------------ Layer 1

;------------------------------------------------------------------------------ workflow-quiesced?
(deftest ^{:stratum 1} workflow-quiesced?-tracks-quiesced-set
  (let [wid-a (random-uuid)
        wid-b (random-uuid)
        stream (atom {:quiesced-workflows #{wid-a}})]
    (is (true?  (workflow-quiesced? stream (evt :x wid-a))))
    (is (false? (boolean (workflow-quiesced? stream (evt :x wid-b)))))
    (is (false? (boolean (workflow-quiesced? stream {:event/type :x}))))
        "missing :workflow/id is treated as not-quiesced — there's nothing to fence"))

;------------------------------------------------------------------------------ rejection-result
(deftest ^{:stratum 1} rejection-result-shape-is-stable
  (let [wid (random-uuid)
        result (rejection-result {:event/type :test/event :workflow/id wid} :workflow-quiesced)]
    (is (true? (:rejected? result)))
    (is (= :workflow-quiesced (:reason result)))
    (is (= wid (:workflow-id result)))
    (is (= :test/event (:event-type result)))))

;------------------------------------------------------------------------------ rejection-if-quiesced
(deftest ^{:stratum 1} rejection-if-quiesced-returns-nil-when-not-fenced
  (let [stream (atom {:quiesced-workflows #{} :logger nil})]
    (is (nil? (rejection-if-quiesced stream (evt))))))

(deftest ^{:stratum 1} rejection-if-quiesced-returns-result-when-fenced
  (let [wid (random-uuid)
        stream (atom {:quiesced-workflows #{wid} :logger nil})
        result (rejection-if-quiesced stream (evt :test/event wid))]
    (is (true? (:rejected? result)))
    (is (= :workflow-quiesced (:reason result)))))

;------------------------------------------------------------------------------ try-acquire-in-flight!
(deftest ^{:stratum 1} try-acquire-in-flight!-acquires-when-not-quiesced
  (let [wid    (random-uuid)
        stream (atom {:in-flight 0 :quiesced-workflows #{}})
        event  (evt :test/event wid)]
    (is (true? (try-acquire-in-flight! stream event))
        "returns true when the workflow is not fenced")
    (is (= 1 (:in-flight @stream))
        ":in-flight is incremented on acquire")))

(deftest ^{:stratum 1} try-acquire-in-flight!-rejects-when-quiesced
  (let [wid    (random-uuid)
        stream (atom {:in-flight 0 :quiesced-workflows #{wid}})
        event  (evt :test/event wid)]
    (is (false? (try-acquire-in-flight! stream event))
        "returns false when the workflow is already fenced")
    (is (= 0 (:in-flight @stream))
        ":in-flight is NOT incremented when fenced — the TOCTOU window is closed")))

;------------------------------------------------------------------------------ with-in-flight
(deftest ^{:stratum 1} concurrent-acquires-count-every-owned-slot
  (let [stream (core/create-event-stream {:sinks []})
        event (evt)
        attempts 32
        acquire (partial try-acquire-in-flight! stream event)
        pending (doall (repeatedly attempts #(future (acquire))))]
    (is (every? true? (map deref pending)))
    (is (= attempts (:in-flight @stream)))))

(deftest ^{:stratum 1} with-in-flight-increments-and-decrements-around-body
  (let [stream   (atom {:in-flight 0})
        observed (atom nil)]
    (with-in-flight stream (evt)
      (fn []
        (reset! observed (:in-flight @stream))
        :body-result))
    (is (= 1 @observed) "body sees the incremented counter")
    (is (= 0 (:in-flight @stream)) "post-call counter is decremented back to zero")))

(deftest ^{:stratum 1} with-in-flight-decrements-on-body-exception
  (let [stream (atom {:in-flight 0})]
    (is (thrown? Exception
                 (with-in-flight stream (evt) (fn [] (throw (RuntimeException. "boom"))))))
    (is (= 0 (:in-flight @stream))
        "decrement runs in finally so a body exception doesn't leak the slot")))

(deftest ^{:stratum 1} with-in-flight-returns-body-value
  (let [stream (atom {:in-flight 0})]
    (is (= :result (with-in-flight stream (evt) (constantly :result))))))

(deftest ^{:stratum 1} with-in-flight-returns-quiesced-sentinel-when-fenced
  ;; Pins the TOCTOU fix at the unit level: with-in-flight bypasses
  ;; body-fn and returns the sentinel when try-acquire-in-flight! finds
  ;; the workflow already fenced during atomic admission.
  (let [wid    (random-uuid)
        stream (atom {:in-flight 0 :quiesced-workflows #{wid}})
        event  (evt :test/event wid)
        result (with-in-flight stream event (fn [] :should-not-reach))]
    (is (= result @quiesced-sentinel)
        "returns quiesced-sentinel when the atomic acquire is denied")
    (is (= 0 (:in-flight @stream))
        ":in-flight must not be incremented when fenced")))

;------------------------------------------------------------------------------ record-event!
(deftest ^{:stratum 1} record-event!-appends-to-events-vector
  (let [stream (atom {:events []})
        e1 (evt) e2 (evt)]
    (record-event! stream e1)
    (record-event! stream e2)
    (is (= [e1 e2] (:events @stream)))))

;------------------------------------------------------------------------------ deliver-to-sink!
(deftest ^{:stratum 1} deliver-to-sink!-calls-the-sink
  (let [calls (atom [])
        sink (fn [e] (swap! calls conj e))
        e (evt)]
    (deliver-to-sink! sink e nil)
    (is (= [e] @calls))))

(deftest ^{:stratum 1} deliver-to-sink!-swallows-and-logs-exceptions
  (let [throwing-sink (fn [_] (throw (RuntimeException. "sink failed")))]
    ;; Logger nil — must not throw on the swallow path.
    (is (= {:sink/durable? false :sink/persisted? false}
           (deliver-to-sink! throwing-sink (evt) nil))
        "exception from sink must not propagate; the outcome records the failure")))

(deftest ^{:stratum 1} deliver-to-sink!-swallows-an-ex-info-and-lets-an-error-it-caused-through
  (let [failure      (ex-info "sink failed" {:reason :fixture})
        ex-info-sink (fn [_] (throw failure))
        error-sink   (fn [_] (throw (AssertionError. "fatal" failure)))]
    (is (= {:sink/durable? false :sink/persisted? false} (deliver-to-sink! ex-info-sink (evt) nil)))
    (is (thrown? AssertionError (deliver-to-sink! error-sink (evt) nil)))))

(deftest ^{:stratum 1} deliver-to-sink!-reports-whether-a-durable-sink-persisted
  (is (= {:sink/durable? true :sink/persisted? true}
         (deliver-to-sink! (durability/durable-sink (fn [_] nil)) (evt) nil)))
  (is (= {:sink/durable? true :sink/persisted? false}
         (deliver-to-sink! (durability/durable-sink (fn [_] (throw (RuntimeException. "disk full"))))
                           (evt) nil)))
  (is (= {:sink/durable? false :sink/persisted? false}
         (deliver-to-sink! (fn [_] nil) (evt) nil))
      "a sink that is not durable never counts as persisting"))

;------------------------------------------------------------------------------ deliver-to-sinks!
(deftest ^{:stratum 1} deliver-to-sinks!-runs-all-sinks-even-when-one-throws
  (let [calls (atom [])
        good-sink (fn [e] (swap! calls conj [:good e]))
        bad-sink (fn [_] (throw (RuntimeException. "boom")))
        another-good-sink (fn [e] (swap! calls conj [:other e]))
        e (evt)]
    (deliver-to-sinks! [good-sink bad-sink another-good-sink] e nil)
    (is (= 2 (count @calls))
        "the bad sink does not stop the others")
    (is (= [:good e] (first @calls)))
    (is (= [:other e] (second @calls)))))

;------------------------------------------------------------------------------ deliver-to-subscriber!
(deftest ^{:stratum 1} deliver-to-subscriber!-respects-filter
  (let [calls (atom [])
        callback (fn [e] (swap! calls conj e))
        accept-fn (constantly true)
        reject-fn (constantly false)
        e (evt)]
    (deliver-to-subscriber! :sub-1 callback reject-fn e nil)
    (is (empty? @calls) "filter rejected — callback must not run")
    (deliver-to-subscriber! :sub-1 callback accept-fn e nil)
    (is (= [e] @calls))))

(deftest ^{:stratum 1} deliver-to-subscriber!-swallows-callback-exceptions
  (let [throwing-cb (fn [_] (throw (RuntimeException. "cb failed")))]
    (is (nil? (deliver-to-subscriber! :sub-1 throwing-cb (constantly true) (evt) nil))
        "callback exception must not propagate")))

(deftest ^{:stratum 1} deliver-to-subscriber!-swallows-filter-exceptions
  (testing "given a filter that throws → the subscriber is logged as failed and the callback does not run"
    (let [calls         (atom [])
          [logger logs] (log/collecting-logger)
          broken-fn     (fn [_] (throw (ex-info "filter failed" {})))]
      (is (nil? (deliver-to-subscriber! :sub-1 #(swap! calls conj %) broken-fn (evt) logger)))
      (is (empty? @calls))
      (is (= [["Event subscriber failed" :sub-1]]
             (map (juxt :log/message (comp :subscriber-id :data)) @logs))))))

(deftest ^{:stratum 1} deliver-to-subscriber!-swallows-an-ex-info-and-lets-an-error-it-caused-through
  (let [failure    (ex-info "cb failed" {:reason :fixture})
        ex-info-cb (fn [_] (throw failure))
        error-cb   (fn [_] (throw (AssertionError. "fatal" failure)))
        accept-all (constantly true)]
    (is (nil? (deliver-to-subscriber! :sub-1 ex-info-cb accept-all (evt) nil)))
    (is (thrown? AssertionError (deliver-to-subscriber! :sub-1 error-cb accept-all (evt) nil)))))

;------------------------------------------------------------------------------ deliver-to-subscribers!
(deftest ^{:stratum 1} deliver-to-subscribers!-applies-filters-and-isolates-failures
  (let [calls (atom [])
        cb-a (fn [e] (swap! calls conj [:a e]))
        cb-b (fn [_] (throw (RuntimeException. "b boom")))
        cb-c (fn [e] (swap! calls conj [:c e]))
        subscribers {:sub-a cb-a :sub-b cb-b :sub-c cb-c}
        ;; sub-c gets a filter that rejects every event.
        filters {:sub-c (constantly false)}
        e (evt)]
    (deliver-to-subscribers! subscribers filters e nil)
    (is (= [[:a e]] @calls)
        "a runs (no filter, accept by default), b throws (swallowed), c is filtered out")))
