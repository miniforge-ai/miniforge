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
(ns ai.miniforge.event-stream.fleet-delivery-test
  (:require [ai.miniforge.event-stream.core :as core]
            [ai.miniforge.event-stream.sinks.factory :as factory]
            [ai.miniforge.event-stream.sinks.fleet :as fleet]
            [ai.miniforge.event-stream.test-helpers.http-mock :as http]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is]])
  (:import [java.util.concurrent Flow$Subscriber]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sender [post opts]
  (fleet/fleet-sink (merge {:url "https://fleet.invalid" :api-key "offline" :batch-size 2
                            :flush-interval-ms 60000 :http-client (http/mock-http-client post)} opts)))

(defn- ^{:stratum 0} response [status] (reify java.net.http.HttpResponse (statusCode [_] status)))

(defn- ^{:stratum 0} payload [request]
  (let [data (java.io.ByteArrayOutputStream.) body (promise)]
    (.subscribe (.get (.bodyPublisher request))
                (reify Flow$Subscriber
                  (onSubscribe [_ sub] (.request sub Long/MAX_VALUE))
                  (onNext [_ buf] (let [chunk (byte-array (.remaining buf))] (.get buf chunk) (.write data chunk)))
                  (onError [_ _] (deliver body nil))
                  (onComplete [_] (deliver body (.toString data "UTF-8")))))
    (some-> (deref body 2000 nil) (json/parse-string true) :events)))

(defn- ^{:stratum 0} drain [sink ms]
  (core/drain! (core/create-event-stream {:sinks [sink]}) {:timeout-ms ms}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} one-deadline-per-batch
  (let [clock (atom []) sent (promise) posts (atom [])
        sink (sender (fn [req _] (swap! posts conj (payload req)) (deliver sent true) (response 200))
                     {:schedule #(swap! clock conj [%1 %2])})
        event {:sequence 1 :message "intact"}]
    (sink event)
    (is (empty? @posts))
    (is (= [60000] (mapv second @clock)))
    (some-> @clock first first (.complete true))
    (is (true? (deref sent 2000 false)))
    (is (= [[event]] @posts))
    (doseq [n [2 3]] (sink {:sequence n}))
    (is (= 2 (count @posts)))
    (is (true? (some-> @clock second first .isDone)))
    (sink {:sequence 4})
    (some-> @clock second first (.complete true))
    (is (:ok? (drain (factory/multi-sink [sink]) 2000)))
    (is (= [[event] [{:sequence 2} {:sequence 3}] [{:sequence 4}]] @posts))))

(deftest ^{:stratum 1} blocked-transport-bounds-drain-and-serializes-sends
  (let [started (promise) release (promise) posts (atom [])
        sink (sender (fn [req _] (swap! posts conj (payload req)) (deliver started true)
                       (deref release 5000 nil) (response 200)) {})
        combined (factory/multi-sink [(factory/multi-sink [sink])])]
    (combined {:n 1})
    (let [shutdown (future (drain combined 100))]
      (is (true? (deref started 2000 false)))
      (let [ready (promise)
            send-more (future (deliver ready true) (combined {:n 2}) (combined {:n 3}))]
        (is (deref ready 2000 false))
        (is (false? (:ok? (deref shutdown 1500 nil))))
        (is (= [[{:n 1}]] @posts))
        (deliver release true)
        (is (nil? (deref send-more 2000 :timeout)))
        (is (:ok? (drain combined 2000)))
        (is (= [[{:n 1}] [{:n 2} {:n 3}]] @posts))))))

(deftest ^{:stratum 1} child-failures-preserve-fan-out
  (let [fail (fn [_] (throw (ex-info "child" {}))) calls (atom [])
        sink (factory/multi-sink [(with-meta fail {:drain fail})
                                  (with-meta #(swap! calls conj %) {:drain (fn [_] (swap! calls conj :drain) {:ok? true})})])]
    (sink :event)
    (is (false? (:ok? (drain sink 1000))))
    (is (= [:event :drain] @calls))))

(deftest ^{:stratum 1} recursive-delivery-cannot-resend-the-active-batch
  (let [posts (atom []) publish (promise)
        sink (sender (fn [req _] (when (= 1 (count (swap! posts conj (payload req))))
                                   (@publish {:n 2}) (@publish {:n 3}))
                       (swap! posts conj :end)
                       (response 200)) {:batch-size 1})]
    (deliver publish sink)
    (sink {:n 1})
    (is (= [[{:n 1}] :end [{:n 2}] :end] @posts))
    (is (false? (:ok? (drain sink 2000))))))

(deftest ^{:stratum 1} failures-surface-without-replay
  (doseq [failure [503 (java.io.IOException.) (InterruptedException.) (AssertionError.)]]
    (let [calls (atom 0)
          sink (sender (fn [_ _] (cond (> (swap! calls inc) 1) (response 200)
                                       (number? failure) (response failure)
                                       :else (throw failure))) {:batch-size 1})]
      (if (instance? AssertionError failure) (is (thrown? AssertionError (sink {}))) (sink {}))
      (is (= (instance? InterruptedException failure) (Thread/interrupted)))
      (sink {})
      (is (false? (:ok? (drain (factory/multi-sink [sink]) 2000))))
      (is (:ok? (drain sink 2000)) "a completed drain acknowledged this failure")
      (is (= 2 @calls)))))

(deftest ^{:stratum 1} real-and-failed-deadlines-both-send
  (doseq [opts [{:flush-interval-ms 50}
                {:schedule (fn [_ _] (throw (java.util.concurrent.RejectedExecutionException.)))}
                {:schedule (fn [a _] (.completeExceptionally a (Exception.)))}]]
    (let [posted (promise) sink (sender (fn [_ _] (deliver posted true) (response 200)) opts)]
      (sink {})
      (is (true? (deref posted 2000 false)))
      (is (:ok? (drain sink 2000))))))
