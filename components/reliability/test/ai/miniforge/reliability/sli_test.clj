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
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.sli-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.reliability.interface :as rel]
   [ai.miniforge.event-stream.interface.stream :as stream]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (java.util.Date.))

(def ^{:stratum 0} one-hour-ms (* 60 60 1000))

;; A fixed past instant: an SLI computed against the wall clock instead of a
;; given now-ms sees an entry at this instant far outside a one-hour window.
(def ^{:stratum 0} fixed-instant-ms 1600000000000)

;; ---------------------------------------------------------------------------- SLO checking
(deftest ^{:stratum 0} slo-check-test
  (testing "SLI-1 below standard target is breach"
    (let [result (rel/check-slo {:sli/name :SLI-1 :sli/value 0.80 :sli/window :7d}
                                :standard)]
      (is (:breached? result))
      (is (= 0.85 (:slo/target result)))))

  (testing "SLI-1 above standard target is not breach"
    (let [result (rel/check-slo {:sli/name :SLI-1 :sli/value 0.90 :sli/window :7d}
                                :standard)]
      (is (not (:breached? result)))))

  (testing "SLI-6 inverted: above target is breach"
    (let [result (rel/check-slo {:sli/name :SLI-6 :sli/value 0.15 :sli/window :7d}
                                :standard)]
      (is (:breached? result))
      (is (= 0.10 (:slo/target result)))))

  (testing "advisory-only returns nil"
    (is (nil? (rel/check-slo {:sli/name :SLI-1 :sli/value 0.50 :sli/window :7d}
                             :best-effort)))))

;; ---------------------------------------------------------------------------- Error budgets
(deftest ^{:stratum 0} error-budget-test
  (testing "healthy budget"
    (let [b (rel/compute-error-budget 0.90 0.85 false)]
      (is (> (:error-budget/remaining b) 0.0))
      (is (not (rel/budget-exhausted? b)))
      (is (not (rel/budget-critical? b)))))

  (testing "exhausted budget"
    (let [b (rel/compute-error-budget 0.80 0.85 false)]
      (is (rel/budget-exhausted? b))))

  (testing "critical but not exhausted"
    (let [b (rel/compute-error-budget 0.855 0.85 false)]
      (is (not (rel/budget-exhausted? b)))
      ;; remaining ~0.033, which is < 0.25 threshold
      (is (rel/budget-critical? b))))

  (testing "inverted SLI budget"
    (let [b (rel/compute-error-budget 0.05 0.10 true)]
      (is (= 0.5 (:error-budget/remaining b)))
      (is (not (rel/budget-exhausted? b))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} two-hours-ago
  (java.util.Date. (- (.getTime ^java.util.Date now) (* 2 one-hour-ms))))

(def ^{:stratum 1} fixed-instant (java.util.Date. fixed-instant-ms))

(defn- ^{:stratum 1} workflow-outcome
  "A workflow entry as the agent's meta.sli-feed/process-event gives it for
   a :workflow/completed or :workflow/failed event."
  ([status] (workflow-outcome status now))
  ([status timestamp] {:status status :timestamp timestamp}))

;; One entry per metrics source, in the shapes sli.clj's computors read.
(def ^{:stratum 1} one-of-each-source
  {:workflow-metrics [{:status :completed :timestamp now}]
   :phase-metrics [{:iterations 1 :success? true
                    :metrics {:duration-ms 10} :timestamp now}]
   :gate-metrics [{:passed? true :timestamp now}]
   :tool-metrics [{:success? true :timestamp now}]
   :failure-events [{:failure/class :failure.class/timeout :timestamp now}]
   :context-metrics [{:stale? false :timestamp now}]})

;; ---------------------------------------------------------------------------- SLI-1: Workflow Success Rate
(deftest ^{:stratum 1} workflow-success-rate-test
  (testing "basic success rate"
    (is (= 1.0 (rel/compute-workflow-success-rate
                 [{:status :completed :timestamp now}
                  {:status :completed :timestamp now}]
                 :7d)))
    (is (= 0.5 (rel/compute-workflow-success-rate
                 [{:status :completed :timestamp now}
                  {:status :failed :timestamp now}]
                 :7d))))

  (testing "escalated counts as success"
    (is (= 1.0 (rel/compute-workflow-success-rate
                 [{:status :completed :timestamp now}
                  {:status :escalated :timestamp now}]
                 :7d))))

  (testing "empty returns 0.0"
    (is (= 0.0 (rel/compute-workflow-success-rate [] :7d))))

  (testing "ignores non-terminal statuses"
    (is (= 1.0 (rel/compute-workflow-success-rate
                 [{:status :completed :timestamp now}
                  {:status :running :timestamp now}]
                 :7d)))))

;; ---------------------------------------------------------------------------- SLI-3: Inner Loop Convergence
(deftest ^{:stratum 1} inner-loop-convergence-test
  (testing "all converge"
    (is (= 1.0 (rel/compute-inner-loop-convergence
                 [{:iterations 2 :success? true :timestamp now}
                  {:iterations 3 :success? true :timestamp now}]
                 :7d))))

  (testing "half converge"
    (is (= 0.5 (rel/compute-inner-loop-convergence
                 [{:iterations 2 :success? true :timestamp now}
                  {:iterations 5 :success? false :timestamp now}]
                 :7d))))

  (testing "skips entries without iterations"
    (is (= 1.0 (rel/compute-inner-loop-convergence
                 [{:iterations 2 :success? true :timestamp now}
                  {:success? false :timestamp now}]
                 :7d)))))

;; ---------------------------------------------------------------------------- SLI-4: Gate Pass Rate
(deftest ^{:stratum 1} gate-pass-rate-test
  (is (= 0.75 (rel/compute-gate-pass-rate
                [{:passed? true :timestamp now}
                 {:passed? true :timestamp now}
                 {:passed? true :timestamp now}
                 {:passed? false :timestamp now}]
                :7d))))

;; ---------------------------------------------------------------------------- SLI-6: Failure Distribution
(deftest ^{:stratum 1} failure-distribution-test
  (testing "correct distribution"
    (let [events [{:failure/class :failure.class/timeout :timestamp now}
                  {:failure/class :failure.class/timeout :timestamp now}
                  {:failure/class :failure.class/unknown :timestamp now}
                  {:failure/class :failure.class/external :timestamp now}]
          dist (rel/compute-failure-distribution events :7d)]
      (is (= 0.5 (get dist :failure.class/timeout)))
      (is (= 0.25 (get dist :failure.class/unknown)))
      (is (= 0.25 (get dist :failure.class/external)))))

  (testing "unknown rate extraction"
    (is (= 0.25 (rel/compute-unknown-failure-rate
                  [{:failure/class :failure.class/timeout :timestamp now}
                   {:failure/class :failure.class/timeout :timestamp now}
                   {:failure/class :failure.class/unknown :timestamp now}
                   {:failure/class :failure.class/external :timestamp now}]
                  :7d)))))

;; ---------------------------------------------------------------------------- Engine
(deftest ^{:stratum 1} engine-test
  (testing "compute-cycle! returns expected structure"
    (let [stream (stream/create-event-stream {:sinks []})
          eng (rel/create-engine stream {:windows [:7d] :tiers [:standard]})
          metrics {:workflow-metrics [{:status :completed :timestamp now}
                                      {:status :completed :timestamp now}
                                      {:status :failed :timestamp now}]
                   :dependency/incidents [{:failure/class :failure.class/external
                                           :failure/source :external-provider
                                           :failure/vendor :anthropic
                                           :dependency/class :rate-limit
                                           :dependency/retryability :retryable
                                           :failure/message "rate limit"}]}
          result (rel/compute-cycle! eng metrics)]
      (is (vector? (:slis result)))
      (is (vector? (:slo-checks result)))
      (is (map? (:budgets result)))
      (is (map? (:dependency-health result)))
      (is (= :degraded (get-in result [:dependency-health :anthropic :dependency/status])))
      (is (contains? #{:nominal :degraded :safe-mode} (:recommendation result)))
      ;; Events should have been emitted
      (is (pos? (count (:events @stream)))))))

;------------------------------------------------------------------------------ Layer 2

;; ---------------------------------------------------------------------------- compute-all-slis
(deftest ^{:stratum 2} compute-all-slis-test
  (testing "given no observations in the window → the SLI is left out"
    (is (= [] (rel/compute-all-slis {} :7d)))
    (is (= [:SLI-1]
           (mapv :sli/name (rel/compute-all-slis
                            {:workflow-metrics [(workflow-outcome :completed)]}
                            :7d))))
    (is (= []
           (rel/compute-all-slis
            {:workflow-metrics [(workflow-outcome :running)]
             :phase-metrics [{:phase :plan :timestamp now}]}
            :7d))
        "a running workflow and a phase with no duration or iterations are not observations")
    (is (= []
           (rel/compute-all-slis
            {:workflow-metrics [(workflow-outcome :completed two-hours-ago)]}
            :1h))
        "an observation outside the window does not count"))
  (testing "given an observation from every source → all seven SLIs are computed"
    (let [results (rel/compute-all-slis one-of-each-source :7d)]
      (is (= [:SLI-1 :SLI-2 :SLI-3 :SLI-4 :SLI-5 :SLI-6 :SLI-7] (mapv :sli/name results)))
      (is (= [1.0 10.0 1.0 1.0 1.0 0.0 0.0] (mapv :sli/value results)))
      (is (every? #(= :7d (:sli/window %)) results))))
  (testing "given a fixed now-ms → the observation check and the value share its cutoff"
    (let [entry (workflow-outcome :completed fixed-instant)
          metrics {:workflow-metrics [entry]}]
      (is (= [{:sli/name :SLI-1 :sli/value 1.0 :sli/window :1h}]
             (rel/compute-all-slis metrics :1h (+ fixed-instant-ms (dec one-hour-ms))))
          "an entry one millisecond inside the window is counted at its value")
      (is (= [] (rel/compute-all-slis metrics :1h (+ fixed-instant-ms one-hour-ms)))
          "an entry exactly one window old has left it"))))
