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
(ns ai.miniforge.cli.workflow-runner.meta-loop-feed-test
  "A spec-driven run feeds the meta loop's metrics store through its own
   event stream: one workflow entry per run, its failure class when it
   fails, and nothing once the run has ended. The cycle after the run
   computes from the run's entry.

   Layer 0: results and store readers
   Layer 1: run-returning; tests that call the harness or read the cycle wait
   Layer 2: tests that call run-returning"
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.cli.workflow-runner :as sut]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.reliability.interface :as rel]
   [ai.miniforge.workflow.interface :as workflow]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private completed-result
  "A pipeline result for a run that completed."
  {:execution/status :completed})

(def ^{:stratum 0} ^:private failed-result
  "A pipeline result for a run that failed on one error."
  {:execution/status :failed
   :execution/errors [{:type :test-failure :message "boom"}]})

(def ^{:stratum 0} ^:private cycles-per-run
  "The meta-loop cycles the runner starts after a run that does not cancel:
   one, finished before the run returns or rethrows its outcome."
  1)

(def ^{:stratum 0} ^:private configured-wait-ms
  "A cycle wait an operator sets, unlike the default."
  250)

(def ^{:stratum 0} ^:private non-positive-wait-ms
  "A cycle wait the runner does not use."
  0)

(def ^{:stratum 0} ^:private runner-cycle
  "The runner's own cycle trigger, in place of the harness's stub, with the default wait, not the host's config."
  {#'sut/trigger-meta-loop-after-workflow! @#'sut/trigger-meta-loop-after-workflow!
   #'control/meta-loop-cycle-wait-ms (constantly @#'control/default-meta-loop-cycle-wait-ms)})

(defn- ^{:stratum 0} store
  "The metrics store of the meta-loop context RUN attached to."
  [run]
  @(:metrics-store (:meta-ctx run)))

(defn- ^{:stratum 0} computed-slis
  "The names of the SLIs the reliability engine of the meta-loop context RUN
   attached to computes from its store."
  [run]
  (let [ctx (:meta-ctx run)]
    (set (map :sli/name (:slis (rel/compute-cycle! (:reliability-engine ctx)
                                                   @(:metrics-store ctx)))))))

(defn- ^{:stratum 0} cycles
  "The cycle-completed events the meta loop published during RUN."
  [run]
  (es/get-events (:event-stream (:meta-ctx run))
                 {:event-type :meta-loop/cycle-completed}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-returning
  "Run a spec whose pipeline returns RESULT, with the cycle waited on."
  [result]
  (harness/run-spec! (constantly result) runner-cycle))

(deftest ^{:stratum 1} a-thrown-run-feeds-a-failed-entry-test
  (testing "given a pipeline that throws → the run rethrows, its failed event lands with a class for SLI-6, and a cycle runs after it"
    (let [run (harness/run-spec! (fn [& _] (throw (ex-info "boom" {}))) runner-cycle)]
      (is (some? (:thrown run)))
      (is (= [:failed] (map :status (:workflow-metrics (store run)))))
      (is (some? (:failure/class (first (:failure-events (store run))))))
      (is (contains? (computed-slis run) :SLI-6))
      (is (= cycles-per-run (count (cycles run))) "one cycle ran after the run"))))

(deftest ^{:stratum 1} an-interrupted-run-feeds-no-entry-test
  (testing "given a pipeline interrupted mid-run → the run rethrows, and its cancellation adds no workflow or failure entry and starts no cycle"
    (let [run (harness/run-spec! (fn [& _] (throw (InterruptedException. "stopped"))) runner-cycle)]
      (is (instance? InterruptedException (:thrown run)))
      (is (empty? (:workflow-metrics (store run))))
      (is (empty? (:failure-events (store run))))
      (is (empty? (cycles run))))))

(deftest ^{:stratum 1} the-cycle-wait-comes-from-config-test
  (testing "given a positive [:workflow :meta-loop-cycle-wait-ms] → the lookup returns it"
    (with-redefs [config/load-merged-config (constantly {:workflow {:meta-loop-cycle-wait-ms configured-wait-ms}})]
      (is (= configured-wait-ms (control/meta-loop-cycle-wait-ms)))))
  (testing "given a cycle that never finishes → the run returns its result once that wait passes"
    (let [release (promise)
          stalled (assoc runner-cycle #'control/meta-loop-cycle-wait-ms (constantly configured-wait-ms)
                         #'agent/run-cycle-from-context! (fn [_ctx] @release))
          run (try (harness/run-spec! (constantly completed-result) stalled) (finally (deliver release nil)))]
      (is (= :completed (get-in run [:result :execution/status])))))
  (testing "given a wait that is not positive → the default"
    (with-redefs [config/load-merged-config (constantly {:workflow {:meta-loop-cycle-wait-ms non-positive-wait-ms}})]
      (is (= @#'control/default-meta-loop-cycle-wait-ms (control/meta-loop-cycle-wait-ms))))))

;; A user config whose :workflow is not a map parses, then fails the merge.
(deftest ^{:stratum 1} a-cycle-wait-that-cannot-be-read-leaves-the-run-alone-test
  (testing "given a cycle-wait lookup that throws → no cycle starts, a completed run returns its result and a thrown run rethrows its own exception"
    (let [unreadable (assoc runner-cycle #'control/meta-loop-cycle-wait-ms (fn [] (throw (IllegalArgumentException. "unreadable config"))))
          completed (harness/run-spec! (constantly completed-result) unreadable)
          thrown (harness/run-spec! (fn [& _] (throw (ex-info "boom" {}))) unreadable)]
      (is (= :completed (get-in completed [:result :execution/status])))
      (is (empty? (cycles completed)) "no cycle started")
      (is (= "boom" (ex-message (:thrown thrown)))))))

(deftest ^{:stratum 1} a-meta-loop-that-cannot-start-leaves-the-run-alone-test
  (testing "given a meta-loop context that throws when built → the run completes and returns its result"
    (let [run (harness/run-spec! (constantly completed-result)
                                 {#'control/meta-loop-context! (fn [] (throw (ex-info "no meta loop" {})))})]
      (is (nil? (:thrown run)))
      (is (= :completed (get-in run [:result :execution/status]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-completed-run-feeds-one-workflow-entry-test
  (testing "given a run that completes → one :completed entry, which the cycle after it computes from"
    (let [run (run-returning completed-result)]
      (is (= [:completed] (map :status (:workflow-metrics (store run)))))
      (is (= cycles-per-run (count (cycles run))) "one cycle ran after the run")
      (is (pos? (:cycle/sli-count (first (cycles run))))))))

(deftest ^{:stratum 2} a-failed-run-feeds-its-failure-class-test
  (testing "given a pipeline that fails → a :failed entry, the class its failed event carries, and SLI-6"
    (let [run (run-returning failed-result)]
      (is (= [:failed] (map :status (:workflow-metrics (store run)))))
      (is (= [(workflow/failure-class failed-result)]
             (map :failure/class (:failure-events (store run)))))
      (is (contains? (computed-slis run) :SLI-6)))))

(deftest ^{:stratum 2} a-cancelled-run-starts-no-cycle-test
  (testing "given a pipeline that returns a cancelled result → no cycle starts after it"
    (is (empty? (cycles (run-returning {:execution/status :cancelled}))))))

(deftest ^{:stratum 2} events-after-the-run-reach-no-store-test
  (testing "given a run that has ended → a later event on its stream adds nothing"
    (let [run (run-returning completed-result)
          before (store run)]
      (es/publish! (:stream run) (es/workflow-completed (:stream run) (random-uuid) :success))
      (is (= before (store run))))))

(comment ::meta-loop-feed-test)
