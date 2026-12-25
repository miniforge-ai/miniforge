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
  (:import [java.net HttpURLConnection]
           [java.util.concurrent Flow$Subscriber]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} wait-ms
  "Allow two seconds for thread scheduling on loaded CI workers, well before the simulated stall."
  2000)

(def ^{:stratum 0 :private true} manual-interval-ms
  "One minute keeps the real alarm outside every manual-clock assertion."
  60000)

(defn- ^{:stratum 0} response [status] (reify java.net.http.HttpResponse (statusCode [_] status)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sender [post opts]
  ;; With two slots one event must wait for a deadline and a pair must send inline.
  (let [offline {:url "https://fleet.invalid" :api-key "offline" :batch-size 2 :flush-interval-ms manual-interval-ms}]
    (fleet/fleet-sink (merge offline {:http-client (http/mock-http-client post)} opts))))

(defn- ^{:stratum 1} payload [request]
  (let [data (java.io.ByteArrayOutputStream.) body (promise)]
    (.subscribe (.get (.bodyPublisher request))
                (reify Flow$Subscriber
                  (onSubscribe [_ sub] (.request sub Long/MAX_VALUE))
                  (onNext [_ buf] (let [chunk (byte-array (.remaining buf))] (.get buf chunk) (.write data chunk)))
                  (onError [_ _] (deliver body nil))
                  (onComplete [_] (deliver body (.toString data java.nio.charset.StandardCharsets/UTF_8)))))
    (some-> (deref body wait-ms nil) (json/parse-string true) :events)))

(defn- ^{:stratum 1} drain? [sink]
  (:ok? (core/drain! (core/create-event-stream {:sinks [sink]}) {:timeout-ms wait-ms})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-deadline-and-size
  (let [posts (atom []) sent (promise) alarms (atom [])]
    (letfn [(post! [req _] (swap! posts conj (payload req)) (deliver sent true) (response HttpURLConnection/HTTP_OK))]
      (let [sink (sender post! {:schedule #(swap! alarms conj [%1 %2])})]
        (sink {:n 1})
        (is (empty? @posts))
        (is (= [manual-interval-ms] (mapv second @alarms)))
        (some-> @alarms first first (.complete true))
        (is (true? (deref sent wait-ms false)))
        (is (= [[{:n 1}]] @posts))
        (doseq [n [2 3]] (sink {:n n}))
        (is (true? (some-> @alarms second first .isDone)))
        (is (drain? sink))
        (is (= [[{:n 1}] [{:n 2} {:n 3}]] @posts))))))

(deftest ^{:stratum 2 :integration true} test-drain-during-stalled-send
  ;; The drain expires before the client is released. The next publisher must still get its own batch.
  (let [started (promise) release (promise) posts (atom []) short-drain-ms 100]
    (letfn [(post! [req _]
              (swap! posts conj (payload req))
              (deliver started true)
              (deref release (* 2 wait-ms) nil)
              (response HttpURLConnection/HTTP_OK))]
      (let [sink (factory/multi-sink [(factory/multi-sink [(sender post! {})])])
            stream (core/create-event-stream {:sinks [sink]})]
        (sink {:n 1})
        (let [shutdown (future (core/drain! stream {:timeout-ms short-drain-ms}))]
          (is (true? (deref started wait-ms false)))
          (let [more (future (sink {:n 2}) (sink {:n 3}))]
            (is (false? (:ok? (deref shutdown wait-ms nil))))
            (is (= [[{:n 1}]] @posts))
            (deliver release true)
            (is (nil? (deref more wait-ms :timeout)))
            (is (drain? sink))
            (is (= [[{:n 1}] [{:n 2} {:n 3}]] @posts))))))))

(deftest ^{:stratum 2} test-bounded-feedback
  ;; Stop after two callbacks so a recursive implementation fails without overflowing the stack.
  (let [posts (atom []) publish (promise) max-callbacks 2]
    (letfn [(post! [req _]
              (swap! posts conj (payload req))
              (when (<= (count (filter vector? @posts)) max-callbacks)
                (@publish {:n 2}) (@publish {:n 3}))
              (swap! posts conj :end)
              (response HttpURLConnection/HTTP_OK))]
      (deliver publish (sender post! {:batch-size 1}))
      (@publish {:n 1})
      (is (= [[{:n 1}] :end [{:n 2}] :end] @posts))
      (is (false? (drain? @publish))))))

(deftest ^{:stratum 2} test-http-failure
  (let [posts (atom 0)]
    (letfn [(unavailable [_ _] (swap! posts inc) (response HttpURLConnection/HTTP_UNAVAILABLE))]
      (let [sink (sender unavailable {:batch-size 1})]
        (sink {})
        (is (false? (drain? sink)))
        (is (drain? sink))
        (is (= 1 @posts))))))
