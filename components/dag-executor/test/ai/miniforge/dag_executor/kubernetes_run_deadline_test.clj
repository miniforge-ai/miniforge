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
(ns ai.miniforge.dag-executor.kubernetes-run-deadline-test
  "A Kubernetes capsule bounded by its run's deadline (N11 §2.2)."
  (:require [ai.miniforge.dag-executor.protocols.executor :as executor]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-admission :as admission]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-creation :as creation]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-run-deadline :as run-deadline]
            [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
            [ai.miniforge.dag-executor.result :as result]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} settings
  {:kubernetes/creation-request-timeout-ms 30000
   :kubernetes/pod-observation-request-timeout-ms 5000
   :kubernetes/pod-ready-timeout-ms 120000
   :kubernetes/pod-ready-poll-interval-ms 2000})

(deftest ^{:stratum 0} test-the-time-left-is-read-from-the-deadline
  (testing "given a deadline ahead or behind the clock → the ms between them"
    (is (= 1500 (run-deadline/ms-left {:deadline-ms 11500} 10000)))
    (is (= -1 (run-deadline/ms-left {:deadline-ms 9999} 10000))))
  (testing "given no deadline → nil"
    (is (nil? (run-deadline/ms-left {} 10000)))))

(deftest ^{:stratum 0} test-the-job-deadline-is-cut-to-the-time-left
  (testing "given 90.5 s or 1 ms left → the time left, rounded up to whole seconds"
    (is (= {:resources/timeout-seconds 91} (run-deadline/bounded-resources {:resources/timeout-seconds 3600} 90500)))
    (is (= {:resources/timeout-seconds 1} (run-deadline/bounded-resources {:resources/timeout-seconds 3600} 1))))
  (testing "given a timeout sooner than the time left → the timeout is kept"
    (is (= {:resources/timeout-seconds 60} (run-deadline/bounded-resources {:resources/timeout-seconds 60} 90500))))
  (testing "given no deadline → unchanged"
    (is (= {:resources/timeout-seconds 3600} (run-deadline/bounded-resources {:resources/timeout-seconds 3600} nil)))))

(defn- ^{:stratum 0} acquired
  "Acquire with ENV-CONFIG from a Kubernetes executor whose kubectl steps
   are stubbed, on a clock that starts at NOW-MS and that each step moves
   on by TAKES-MS's entry for it (:create, :ready or :retain). Returns
   the result and what each step was given."
  ([env-config] (acquired env-config (System/currentTimeMillis) {}))
  ([env-config now-ms takes-ms]
   (let [seen  (atom {})
         clock (atom now-ms)
         took! (fn [step] (swap! clock + (get takes-ms step 0)))]
     (with-redefs [run-deadline/now-ms (fn [] @clock)
                   creation/create! (fn [_ job timeout-ms]
                                      (swap! seen assoc :deadline-seconds (get-in job [:spec :activeDeadlineSeconds])
                                             :create-timeout-ms timeout-ms)
                                      (took! :create)
                                      (result/ok {:job "created"}))
                   client/wait-for-pod-ready (fn [_ _ _ config]
                                               (swap! seen assoc :ready-timeout-ms (:kubernetes/pod-ready-timeout-ms config))
                                               (took! :ready)
                                               (result/ok {:pod "ready"}))
                   admission/retain! (fn [_ _ _ timeout-ms _ _]
                                       (swap! seen assoc :retain-timeout-ms timeout-ms)
                                       (took! :retain)
                                       (result/ok {:environment-id "capsule"}))]
       (let [acquired (executor/acquire-environment! (kubernetes/create-kubernetes-executor {:namespace "capsules"})
                                                     (random-uuid) env-config)]
         [acquired @seen])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-request-and-the-pod-wait-are-cut-to-the-time-left
  (testing "given 4 s left → each of the three bounds is 4 s, and the poll
            interval, not a bound, is kept"
    (is (= (assoc settings
                  :kubernetes/creation-request-timeout-ms 4000
                  :kubernetes/pod-observation-request-timeout-ms 4000
                  :kubernetes/pod-ready-timeout-ms 4000)
           (run-deadline/bounded-config settings 4000))))
  (testing "given 90 s left → the settings sooner than that are kept"
    (is (= (assoc settings :kubernetes/pod-ready-timeout-ms 90000) (run-deadline/bounded-config settings 90000))))
  (testing "given no deadline → unchanged"
    (is (= settings (run-deadline/bounded-config settings nil))))
  (testing "given the deadline passed → at least 1 ms, since 0 can read as no bound"
    (is (= 1 (:kubernetes/creation-request-timeout-ms (run-deadline/bounded-config settings -50))))))

(deftest ^{:stratum 1} test-past-the-deadline-no-job-is-created
  (testing "given a deadline already passed → :timeout with the catalog text,
            and no kubectl step ran"
    (let [[acquired seen] (acquired {:deadline-ms (- (System/currentTimeMillis) 1)})]
      (is (= :timeout (get-in acquired [:error :code])))
      (is (= (messages/t :kubernetes/deadline-passed) (get-in acquired [:error :message])))
      (is (= {} seen)))))

(deftest ^{:stratum 1} test-the-job-and-each-step-end-by-the-deadline
  (let [[acquired seen] (acquired {:deadline-ms (+ (System/currentTimeMillis) 4000)})]
    (testing "given 4 s left → the Job's activeDeadlineSeconds is 3 to 4 s, not 3600"
      (is (result/ok? acquired))
      (is (<= 3 (:deadline-seconds seen) 4)))
    (testing "given 4 s left → the creation request, the pod wait and the
              observation get the time left"
      (is (<= 3000 (:create-timeout-ms seen) 4000))
      (is (<= 3000 (:ready-timeout-ms seen) 4000))
      (is (<= 3000 (:retain-timeout-ms seen) 4000)))))

(deftest ^{:stratum 1} test-a-later-step-gets-what-the-earlier-ones-left
  (testing "given 4 s at the start, a 3 s creation and a 0.5 s pod wait → the
            creation gets 4 s, the pod wait 1 s and the observation 0.5 s"
    (let [[acquired seen] (acquired {:deadline-ms 14000} 10000 {:create 3000 :ready 500})]
      (is (result/ok? acquired))
      (is (= {:deadline-seconds 4 :create-timeout-ms 4000 :ready-timeout-ms 1000 :retain-timeout-ms 500}
             seen)))))

(deftest ^{:stratum 1} test-without-a-deadline-the-configured-bounds-apply
  (testing "given no deadline → 3600 s for the Job and the configured bounds"
    (let [[acquired seen] (acquired {})]
      (is (result/ok? acquired))
      (is (= {:deadline-seconds 3600 :create-timeout-ms 30000 :ready-timeout-ms 120000 :retain-timeout-ms 5000}
             seen)))))
