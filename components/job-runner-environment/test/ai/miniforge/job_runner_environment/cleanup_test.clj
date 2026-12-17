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
(ns ai.miniforge.job-runner-environment.cleanup-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-cleanup-withdraws-after-release-and-preserves-interrupt
  (let [caller (Thread/currentThread)
        events (atom [])
        threads (atom [])
        first? (atom true)
        busy (anomaly/sub-anomaly :conflict :anomalies.execution-grant/admission-busy "fixture busy" {})
        revoke! (fn [_]
                  (swap! threads conj (Thread/currentThread))
                  (swap! events conj :revoke)
                  (if (compare-and-set! first? true false) busy true))
        authority {:lease-store-pin! (constantly {})
                   :close-placement! (constantly {})
                   :revoke-credential! revoke!
                   :finish-placement! (fn [& _] (swap! events conj :settle) true)}
        result (with-redefs [env/pin-lease-controller (fn [c _] c)
                              env/release! (fn [& _]
                                            (swap! threads conj (Thread/currentThread))
                                            (swap! events conj :release)
                                            {:call/outcome :outcome/applied})]
                 (try
                   (.interrupt caller)
                   (let [finished (cleanup/finish! nil authority nil nil "id" {:binding :fixture})]
                     [finished (Thread/interrupted)])
                   (finally (Thread/interrupted))))]
    (is (= [true true] result))
    (is (= [:revoke :release :revoke :settle] @events))
    (is (every? #(not (identical? caller %)) @threads))))

(deftest ^{:stratum 0} test-unconfirmed-withdrawal-keeps-cleanup-pending
  (let [busy (anomaly/sub-anomaly :conflict :anomalies.execution-grant/admission-busy "fixture busy" {})
        settled (atom false)
        authority {:lease-store-pin! (constantly {})
                   :close-placement! (constantly {})
                   :revoke-credential! (constantly busy)
                   :finish-placement! (fn [& _] (reset! settled true))}]
    (with-redefs [env/pin-lease-controller (fn [c _] c)
                  cleanup/retry-window-ms 1
                  env/release! (constantly {:call/outcome :outcome/applied})]
      (is (not (cleanup/finish! nil authority nil nil "id" {:binding :fixture}))))
    (is (false? @settled))))

(deftest ^{:stratum 0} test-verified-deletion-can-recheck-model-drain
  (doseq [deleted? [true false]]
    (let [releases (atom 0)
          settled (atom false)
          authority {:lease-store-pin! (constantly {})
                   :close-placement! (constantly {})
                   :revoke-credential! (constantly true)
                     :finish-placement! (fn [& _] (reset! settled true))}]
      (with-redefs [env/pin-lease-controller (fn [c _] c)
                    env/placement-deleted? (constantly deleted?)
                    env/release! (fn [& _] {:call/outcome (if (= 1 (swap! releases inc)) :outcome/uncertain :outcome/applied)})]
        (is (= deleted? (boolean (cleanup/finish! nil authority nil nil "id" "placement")))))
      (is (= (if deleted? 2 1) @releases))
      (is (= deleted? @settled)))))

(deftest ^{:stratum 0} test-partial-acquire-releases-known-lease
  (let [lease {:lease/tenant-id (random-uuid) :lease/run-id (random-uuid) :lease/task-id (random-uuid)
               :lease/environment-uid "fixture" :lease/generation 1}
        calls (atom [])]
    (with-redefs [env/pin-lease-controller (fn [c _] c)
                              env/release! (fn [_ acting received] (swap! calls conj [acting received]))]
      (cleanup/release-partial! nil :fixture (anomaly/anomaly :fault "fixture partial acquire" {:environment/lease lease}))
      (cleanup/release-partial! nil :fixture (anomaly/anomaly :fault "fixture absent lease" {})))
    (is (= [[:fixture lease]] @calls))))
