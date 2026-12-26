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
(ns ai.miniforge.worker-model.placement-ledger-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.worker-model.hosted :as hosted]
   [ai.miniforge.worker-model.interface :as model]
   [ai.miniforge.worker-model.placement-ledger :as placement]
   [ai.miniforge.worker-model.readiness-settings :as readiness]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ample-wait-ms
  "Longer than any answer below takes, on a busy host too."
  10000)

(def ^{:stratum 0} short-wait-ms
  "For a probe that never answers: each call takes this long."
  5)

(defn ^{:stratum 0} elapsed-ms
  "How long `f` takes."
  [f]
  (let [start (System/nanoTime)]
    (f)
    (quot (- (System/nanoTime) start) 1000000)))

(deftest ^{:stratum 0} hosted-authority-passes-its-wait-to-the-probe-test
  (let [options {:environment {:controller/model-authority {:store/backend :fixture}}}]
    ;; The options are only as complete as this wiring needs, so any map is valid.
    (with-redefs [hosted/Options          :map
                  placement/bounded-probe (fn [_ wait-ms] wait-ms)]
      (testing "given a caller's wait → the probe gets it"
        (is (= 5 (:placement-ready? (model/hosted-authority (assoc options :readiness-wait-ms 5))))))
      (testing "given none → the probe gets the shipped one"
        (is (= (:readiness/wait-ms @readiness/defaults)
               (:placement-ready? (model/hosted-authority options))))))))

(deftest ^{:stratum 0} readiness-settings-are-validated-when-loaded-test
  (testing "given the shipped settings → they load"
    (is (pos-int? (:readiness/wait-ms @readiness/defaults))))
  (testing "given an invalid setting → an anomaly names its key, and no authority is made"
    (doseq [[setting value] [[:readiness/wait-ms 60001] [:readiness/retry-budget-ms 0] [:readiness/retry-pause-ms "25"]]]
      (let [invalid (readiness/validated (assoc @readiness/defaults setting value))]
        (is (= :anomalies.worker-model/readiness-settings-invalid (anomaly/subtype invalid)))
        (is (= [setting] (keys (get-in invalid [:anomaly/data :errors]))))
        (with-redefs [readiness/defaults (delay invalid)]
          (is (= invalid (model/hosted-authority {})))))))
  (testing "given EDN without the settings → an anomaly"
    (is (anomaly/anomaly? (readiness/validated (readiness/parsed (StringReader. "{}"))))))
  (testing "given malformed EDN or no file → an anomaly says why, instead of a throw"
    (doseq [source [(StringReader. "{:worker-model/readiness {") nil]]
      (let [unread (readiness/parsed source)]
        (is (= :anomalies.worker-model/readiness-settings-invalid (anomaly/subtype unread)))
        (is (string? (first (get-in unread [:anomaly/data :errors :config/edn]))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-readiness-shares-one-in-flight-probe
  (let [entered (promise)
        release (promise)
        calls (atom 0)
        probe (placement/bounded-probe #(do (swap! calls inc) (deliver entered true) @release) ample-wait-ms)
        first (future (probe))]
    (try
      (is (true? (deref entered 2000 false)))
      (future (Thread/sleep 100) (deliver release true))
      (is (true? (probe)))
      (is (true? (deref first 2000 false)))
      (is (= 1 @calls))
      (finally (deliver release true)))))

(deftest ^{:stratum 1} a-call-waits-no-longer-than-its-wait-test
  (testing "given a probe that never answers and a short wait → false, sooner than the default wait"
    (let [release (promise)
          probe   (placement/bounded-probe #(deref release) short-wait-ms)]
      (try
        ;; The best of three: a busy host can hold up one of them.
        (is (some #(< % (:readiness/wait-ms @readiness/defaults))
                  (repeatedly 3 (fn [] (elapsed-ms #(is (false? (probe))))))))
        (finally (deliver release true))))))

(deftest ^{:stratum 1} test-readiness-wait-and-peer-contention-are-bounded
  (let [entered (promise)
        release (promise)
        calls (atom 0)
        probe (placement/bounded-probe #(do (swap! calls inc) (deliver entered true) @release) short-wait-ms)
        busy (anomaly/sub-anomaly :conflict :anomalies.execution-grant/admission-busy "fixture busy" {})
        attempts (atom 0)
        retry (placement/bounded-probe #(if (= 1 (swap! attempts inc)) busy true) ample-wait-ms)]
    (try
      (is (false? (probe)))
      (is (false? (probe)))
      (is (true? (deref entered ample-wait-ms false)))
      (is (= 1 @calls))
      (is (true? (retry)))
      (is (= 2 @attempts))
      (finally (deliver release true)))))
