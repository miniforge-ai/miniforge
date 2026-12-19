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
(ns ai.miniforge.latency.interface-test
  (:require
   [ai.miniforge.latency.interface :as latency]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} clock-of
  "A clock returning `readings` in turn, logging each read to `log`."
  [log readings]
  (let [left (atom readings)]
    (fn [] (swap! log conj :clock) (let [[reading] @left] (swap! left rest) reading))))

(defn- ^{:stratum 0} span
  [span-name ms & [attributes]]
  (cond-> {:span/name span-name :span/start-ms 0 :span/end-ms ms :span/ms ms :span/bucket (latency/bucket ms)}
    attributes (assoc :span/attributes attributes)))

(deftest ^{:stratum 0} test-each-duration-falls-in-the-bucket-whose-edge-it-is-below
  (doseq [[ms expected] [[0 :latency/instant] [99 :latency/instant] [100 :latency/flow] [999 :latency/flow]
                         [1000 :latency/attention] [9999 :latency/attention] [10000 :latency/waiting]
                         [99999 :latency/waiting] [100000 :latency/away] [Long/MAX_VALUE :latency/away]]]
    (testing (str "given " ms " ms → " expected)
      (is (= expected (latency/bucket ms))))))

(defn- ^{:stratum 0} failing-after
  "A clock that reads 0 `reads` times, then throws `thrown`."
  [reads thrown]
  (let [left (atom reads)]
    (fn [] (if (neg? (swap! left dec)) (throw thrown) 0))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-timed-keeps-the-span-and-returns-the-value-as-is
  (let [log (atom [])
        state (Object.)
        fields {:span/name :judge/observe :span/parent :judge/call :span/attributes {:attempt 2}}
        value (latency/timed (clock-of log [1000 1250]) #(swap! log conj %) #(swap! log conj %) fields #(do (swap! log conj :thunk) state))
        span (peek @log)]
    (is (identical? state value))
    (is (= [:clock :thunk :clock span] @log))
    (is (= (assoc fields :span/start-ms 1000 :span/end-ms 1250 :span/ms 250 :span/bucket :latency/flow) span))
    (is (m/validate latency/Span span))))

(deftest ^{:stratum 1} test-timed-keeps-a-thrown-span-then-throws-the-same-throwable
  (doseq [^Throwable thrown [(ArithmeticException. "part") (InterruptedException. "stop") (StackOverflowError.)]]
    (testing (str "given a thunk that throws " (.getSimpleName (class thrown)) " → its span kept, then the same one")
      (let [kept (atom [])
            [caught kept-first] (try (latency/timed (clock-of (atom []) [0 7]) #(swap! kept conj %) #(swap! kept conj %)
                                                    {:span/name :a} #(throw thrown))
                                     (catch Throwable t [t @kept]))]
        (is (identical? thrown caught))
        (is (= [{:span/name :a :span/start-ms 0 :span/end-ms 7 :span/ms 7 :span/bucket :latency/instant
                 :span/outcome :threw}]
               kept-first))
        (is (m/validate latency/Span (first kept-first)))
        (is (empty? (.getSuppressed thrown))))))
  (testing "given a thunk that sets the interrupt flag and throws → the flag is still set after"
    (let [caught (try (latency/timed (clock-of (atom []) [0 1]) (constantly nil) identity {:span/name :a}
                                     #(do (.interrupt (Thread/currentThread)) (throw (InterruptedException.))))
                      (catch InterruptedException _ :caught))
          still-set? (Thread/interrupted)]
      (is (= [:caught true] [caught still-set?]))))
  (testing "given a keep! that throws on the throw path → the thunk's throwable, keep!'s failure suppressed on it"
    (let [thrown (IllegalStateException. "part")
          failed (RuntimeException. "sink")
          lost (atom [])
          caught (try (latency/timed (clock-of (atom []) [0 1]) (fn [_] (throw failed)) #(swap! lost conj %)
                                     {:span/name :a} #(throw thrown))
                      (catch Throwable t t))]
      (is (identical? thrown caught))
      (is (= [[failed] [failed]] [(vec (.getSuppressed thrown)) @lost]))))
  (testing "given a keep! that throws the thunk's own throwable → that throwable, unchanged, nothing suppressed"
    (let [thrown (IllegalStateException. "part")
          caught (try (latency/timed (clock-of (atom []) [0 1]) (fn [_] (throw thrown)) identity
                                     {:span/name :a} #(throw thrown))
                      (catch Throwable t t))]
      (is (identical? thrown caught))
      (is (empty? (.getSuppressed thrown))))))

(deftest ^{:stratum 1} test-a-span-that-cannot-be-timed-changes-nothing-else
  (let [down (RuntimeException. "down")]
    (doseq [[label clock keep!] [["a clock that throws at the start" (failing-after 0 down) identity]
                                 ["a clock that throws at the end" (failing-after 1 down) identity]
                                 ["a keep! that throws" (constantly 0) (fn [_] (throw down))]]]
      (testing (str "given " label " → the thunk's value, its one run, and the failure reported once")
        (let [log (atom [])
              value (latency/timed clock #(do (keep! %) (swap! log conj %)) #(swap! log conj %) {:span/name :a}
                                   #(do (swap! log conj :ran) :value))]
          (is (= :value value))
          (is (= {:ran 1 down 1} (frequencies @log))))))
    (testing "given a clock that throws at the start, and a thunk that throws → its throwable as it was"
      (let [thrown (IllegalStateException. "part")
            caught (try (latency/timed (failing-after 0 down) identity identity {:span/name :a} #(throw thrown))
                        (catch Throwable t t))]
        (is (= [thrown []] [caught (vec (.getSuppressed thrown))])))))
  (testing "given a clock that reads no number → reported, as when it throws"
    (let [lost (atom [])]
      (is (= :value (latency/timed (constantly nil) identity #(swap! lost conj %) {:span/name :a} (constantly :value))))
      (is (= 1 (count @lost))))))

(deftest ^{:stratum 1} test-summary-says-where-the-call-time-went
  (let [call (span :judge/call 11500 {:snapshots 3})
        parts (concat (repeat 3 (span :judge/observe 100)) (repeat 3 (span :judge/check 400))
                      (repeat 2 (span :judge/pause 5000)))
        result (latency/summary call parts)]
    (is (= {:summary/name :judge/call :summary/ms 11500 :summary/bucket :latency/waiting
            :summary/parts {:judge/observe {:part/ms 300 :part/share (double 300/11500)}
                            :judge/check {:part/ms 1200 :part/share (double 1200/11500)}
                            :judge/pause {:part/ms 10000 :part/share (double 10000/11500)}}
            :summary/largest :judge/pause :summary/attributes {:snapshots 3}}
           result))
    (is (m/validate latency/Summary result)))
  (testing "given parts of equal time → the first to appear is the largest"
    (is (= :b (:summary/largest (latency/summary (span :call 10) [(span :b 5) (span :a 5)])))))
  (testing "given more equal parts than a small map holds in order → the first to appear, either way round"
    (doseq [order [(range 20) (reverse (range 20))]]
      (let [parts (map #(span (keyword (str "part-" %)) 5) order)]
        (is (= (:span/name (first parts)) (:summary/largest (latency/summary (span :call 100) parts)))))))
  (testing "given no parts → no parts and no largest"
    (is (= [{} nil] ((juxt :summary/parts :summary/largest) (latency/summary (span :call 10) [])))))
  (testing "given a call of 0 ms → every share 0.0"
    (is (= {:a {:part/ms 0 :part/share 0.0}} (:summary/parts (latency/summary (span :call 0) [(span :a 0)])))))
  (testing "given a call without attributes → none in the summary"
    (is (not (contains? (latency/summary (span :call 10) []) :summary/attributes)))))
