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

(def ^{:stratum 0} ^:private packaged
  "kubernetes.edn's packaged task timeout."
  {:resources/timeout-seconds 3600})

(def ^{:stratum 0} ^:private six-hours-seconds (* 6 60 60))

(def ^{:stratum 0} ^:private six-hours-ms (* 6 60 60 1000))

(def ^{:stratum 0} ^:private part-second-ms
  "90.5 s left, which rounds up to `part-second-seconds`."
  90500)

(def ^{:stratum 0} ^:private part-second-seconds 91)

(def ^{:stratum 0} ^:private one-ms 1)

(def ^{:stratum 0} ^:private one-second 1)

(def ^{:stratum 0} ^:private short-task {:resources/timeout-seconds 60})

(def ^{:stratum 0} ^:private long-task {:resources/timeout-seconds 7200})

(def ^{:stratum 0} ^:private short-operator
  "An operator's executor timeout: later than `short-task`'s, sooner than
   6 h."
  {:resources/timeout-seconds 120})

(def ^{:stratum 0} ^:private long-operator
  "An operator's executor timeout later than 90.5 s."
  {:resources/timeout-seconds 7200})

(def ^{:stratum 0} ^:private no-timeouts
  "The timeouts set when neither the task nor the operator set one."
  [])

(defn- ^{:stratum 0} timeouts-of
  "The timeouts BUDGETS set, as `bounded-resources` takes them."
  [& budgets]
  (mapv :resources/timeout-seconds budgets))

(def ^{:stratum 0} ^:private start-ms
  "The clock `acquired` starts at."
  10000)

(defn- ^{:stratum 0} acquired
  "Acquire with ENV-CONFIG from a Kubernetes executor whose kubectl steps
   are stubbed, on a clock that starts at NOW-MS and that each step moves
   on by TAKES-MS's entry for it (:create, :ready or :retain). Returns
   the result and what each step was given."
  ([env-config] (acquired env-config (System/currentTimeMillis) {}))
  ([env-config now-ms takes-ms] (acquired env-config now-ms takes-ms {}))
  ([env-config now-ms takes-ms operator]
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
       (let [acquired (executor/acquire-environment! (kubernetes/create-kubernetes-executor
                                                      (merge {:namespace "capsules"} operator))
                                                     (random-uuid) env-config)]
         [acquired @seen])))))

(def ^{:stratum 0} ^:private reachable
  "kubectl cluster-info's reply from a cluster that answers."
  {:exit 0 :out "Kubernetes control plane is running" :err ""})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-availability-check-ends-by-the-deadline
  (testing "given no time left → the cluster is unavailable, and kubectl does not run"
    (let [ran (atom false)]
      (with-redefs [client/run-kubectl         (fn [& _] (reset! ran true) reachable)
                    client/run-kubectl-bounded (fn [& _] (reset! ran true) reachable)]
        (let [info (client/cluster-info nil 0)]
          (is (false? (:available? info)))
          (is (= (messages/t :descriptor/probe-deadline-passed) (:reason info)))
          (is (false? @ran))))))
  (testing "given time left → kubectl is stopped by then"
    (let [bound (atom nil)]
      (with-redefs [client/run-kubectl-bounded (fn [_ timeout-ms _ & _] (reset! bound timeout-ms) reachable)]
        (is (true? (:available? (client/cluster-info nil 1500))))
        (is (= 1500 @bound)))))
  (testing "given no deadline → kubectl runs as before, with no bound"
    (let [bounded? (atom false)]
      (with-redefs [client/run-kubectl         (fn [& _] reachable)
                    client/run-kubectl-bounded (fn [& _] (reset! bounded? true) reachable)]
        (is (true? (:available? (client/cluster-info nil nil))))
        (is (false? @bounded?))))))

(deftest ^{:stratum 1} test-an-executor-past-its-runs-deadline-is-unavailable
  (testing "given an executor configured with a passed :deadline-ms → available? says no, and kubectl does not run"
    (let [ran (atom false)]
      (with-redefs [client/run-kubectl         (fn [& _] (reset! ran true) reachable)
                    client/run-kubectl-bounded (fn [& _] (reset! ran true) reachable)]
        (let [availability (executor/available? (kubernetes/create-kubernetes-executor {:deadline-ms 1}))]
          (is (false? (get-in availability [:data :available?])))
          (is (false? @ran)))))))

(deftest ^{:stratum 1} test-the-job-deadline-is-the-time-left-or-a-sooner-task-timeout
  (testing "given no task timeout and 6 h, 90.5 s or 1 ms left → the time left,
            rounded up to whole seconds, not the packaged 3600"
    (is (= {:resources/timeout-seconds six-hours-seconds} (run-deadline/bounded-resources packaged no-timeouts six-hours-ms)))
    (is (= {:resources/timeout-seconds part-second-seconds} (run-deadline/bounded-resources packaged no-timeouts part-second-ms)))
    (is (= {:resources/timeout-seconds one-second} (run-deadline/bounded-resources packaged no-timeouts one-ms))))
  (testing "given a task timeout sooner than the time left → the task's timeout"
    (is (= short-task (run-deadline/bounded-resources short-task (timeouts-of short-task) part-second-ms))))
  (testing "given a task timeout later than the time left → the time left"
    (is (= {:resources/timeout-seconds part-second-seconds}
           (run-deadline/bounded-resources long-task (timeouts-of long-task) part-second-ms))))
  (testing "given no deadline → unchanged, with or without a task timeout"
    (is (= packaged (run-deadline/bounded-resources packaged no-timeouts nil)))
    (is (= short-task (run-deadline/bounded-resources short-task (timeouts-of short-task) nil)))))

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

(deftest ^{:stratum 1} test-a-job-lives-as-long-as-its-run-unless-its-task-sets-less
  (testing "given 6 h left and no task timeout → the Job's activeDeadlineSeconds is 6 h, not 3600"
    (let [[acquired seen] (acquired {:deadline-ms (+ start-ms six-hours-ms)} start-ms {})]
      (is (result/ok? acquired))
      (is (= six-hours-seconds (:deadline-seconds seen)))))
  (testing "given 6 h left and a task timeout of 60 s → 60 s"
    (let [[acquired seen] (acquired {:deadline-ms (+ start-ms six-hours-ms) :resources short-task} start-ms {})]
      (is (result/ok? acquired))
      (is (= (:resources/timeout-seconds short-task) (:deadline-seconds seen)))))
  (testing "given no deadline and a task timeout of 60 s → 60 s"
    (let [[acquired seen] (acquired {:resources short-task})]
      (is (result/ok? acquired))
      (is (= (:resources/timeout-seconds short-task) (:deadline-seconds seen))))))

(deftest ^{:stratum 1} test-an-operator-timeout-caps-the-job-under-a-deadline
  (testing "given 6 h left and an operator timeout of 120 s → 120 s"
    (let [[acquired seen] (acquired {:deadline-ms (+ start-ms six-hours-ms)} start-ms {} short-operator)]
      (is (result/ok? acquired))
      (is (= (:resources/timeout-seconds short-operator) (:deadline-seconds seen)))))
  (testing "given 90.5 s left and an operator timeout of 7200 s → the time left"
    (let [[_ seen] (acquired {:deadline-ms (+ start-ms part-second-ms)} start-ms {} long-operator)]
      (is (= part-second-seconds (:deadline-seconds seen)))))
  (testing "given 6 h left, an operator timeout of 120 s and a task timeout of 60 s → 60 s"
    (let [[_ seen] (acquired {:deadline-ms (+ start-ms six-hours-ms) :resources short-task} start-ms {}
                             short-operator)]
      (is (= (:resources/timeout-seconds short-task) (:deadline-seconds seen))))))

(deftest ^{:stratum 1} test-without-a-deadline-the-task-then-the-operator-then-3600-applies
  (testing "given no deadline, an operator timeout of 120 s and a task timeout of
            7200 s → the task's 7200 s"
    (let [[_ seen] (acquired {:resources long-task} start-ms {} short-operator)]
      (is (= (:resources/timeout-seconds long-task) (:deadline-seconds seen)))))
  (testing "given no deadline and an operator timeout of 120 s alone → 120 s"
    (let [[_ seen] (acquired {} start-ms {} short-operator)]
      (is (= (:resources/timeout-seconds short-operator) (:deadline-seconds seen)))))
  (testing "given no deadline and neither → the packaged 3600"
    (let [[_ seen] (acquired {} start-ms {} {})]
      (is (= (:resources/timeout-seconds packaged) (:deadline-seconds seen))))))

(deftest ^{:stratum 1} test-without-a-deadline-the-configured-bounds-apply
  (testing "given no deadline → 3600 s for the Job and the configured bounds"
    (let [[acquired seen] (acquired {})]
      (is (result/ok? acquired))
      (is (= {:deadline-seconds 3600 :create-timeout-ms 30000 :ready-timeout-ms 120000 :retain-timeout-ms 5000}
             seen)))))
