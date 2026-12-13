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
(ns ai.miniforge.job-runner.conformance-integration-test
  "The conformance suite passes a runner that keeps every guarantee, in
   FIFO or LIFO order, and fails each runner that breaks one."
  (:require
   [ai.miniforge.job-runner.conformance-scenario :as sc]
   [ai.miniforge.job-runner.fake-runner :as fake]
   [ai.miniforge.job-runner.interface :as job-runner]
   [ai.miniforge.job-runner.interface.protocol :as protocol]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} check-ids
  #{:start/answers-at-once :shutdown/after-every-run-ends-names-nothing :start/answers-the-run-id
    :run/claims-then-finishes-once-with-the-outcome :run/runs-under-the-run-id-with-the-inputs
    :claim/unheld-claim-runs-nothing-and-ends :start/past-capacity-is-refused-and-never-claimed
    :start/a-queued-or-running-run-is-refused-and-runs-once :start/concurrent-duplicate-is-refused
    :shutdown/drops-queued-and-names-unfinished
    :shutdown/leaves-taken-runs-claimed-without-an-outcome :shutdown/refuses-new-starts
    :shutdown/taken-runs-still-record-their-outcome :shutdown/dropped-and-refused-runs-never-claimed})

(def ^{:stratum 0} breakages
  "Each guarantee the fake can break, and the check that must fail for it."
  {:ignores-claims :claim/unheld-claim-runs-nothing-and-ends
   :runs-on-nil :claim/unheld-claim-runs-nothing-and-ends
   :refuses-unheld-after-admission :claim/unheld-claim-runs-nothing-and-ends
   :starts-twice :start/a-queued-or-running-run-is-refused-and-runs-once
   :starts-queued-twice :start/a-queued-or-running-run-is-refused-and-runs-once
   :races-duplicate :start/concurrent-duplicate-is-refused
   :repeats-at-shutdown :start/concurrent-duplicate-is-refused
   :drops-accepted :start/a-queued-or-running-run-is-refused-and-runs-once
   :unbounded :start/past-capacity-is-refused-and-never-claimed
   :runs-overflow :start/past-capacity-is-refused-and-never-claimed
   :runs-dropped :shutdown/dropped-and-refused-runs-never-claimed
   :runs-after-shutdown :shutdown/dropped-and-refused-runs-never-claimed
   :keeps-queued :shutdown/drops-queued-and-names-unfinished
   :refuses-blocked-after-admission :shutdown/drops-queued-and-names-unfinished
   :waits-for-shutdown :shutdown/drops-queued-and-names-unfinished
   :accepts-after-shutdown :shutdown/refuses-new-starts
   :finishes-twice :run/claims-then-finishes-once-with-the-outcome
   :runs-before-claim :run/runs-under-the-run-id-with-the-inputs
   :runs-in-start :start/answers-at-once
   :blocks-when-full :start/answers-at-once})

(defn ^{:stratum 0} ids
  "Every check's id, the ids of the checks that failed, and whether every
   gate the suite made was delivered, for the fake runner with the
   guarantees `breaks` names broken."
  [breaks]
  (let [shape (cond-> fake/shape
                (some breaks [:lifo :drops-accepted :starts-queued-twice]) (assoc :capacity fake/lifo-capacity))
        scripts (atom [])
        build #(do (swap! scripts conj %) (fake/runner % breaks (:capacity shape)))
        checks (job-runner/check-adapter (assoc shape :build build))]
    [(set (map :check/id checks)) (set (map :check/id (remove :check/passed? checks)))
     (every? #(realized? (get-in % [:workflows "blocks" :blocks])) @scripts)]))

(deftest ^{:stratum 0} test-aborted-groups-cancel-start-and-close-the-runner
  (testing "given starts that block on the adapter's own promise → calls end and each adapter closes"
    (let [interrupted (atom 0)
          closed (atom 0)
          build (fn [_]
                  (reify protocol/JobRunner
                    (start! [_ _]
                      (try @(promise)
                           (finally (swap! interrupted inc))))
                    (shutdown! [_]
                      (swap! closed inc)
                      sc/nothing-left)))
          checks (with-redefs [sc/patience-ms 1000]
                   (job-runner/check-adapter (assoc fake/shape :build build)))]
      (is (= [[:start/answers-at-once false]] (mapv (juxt :check/id :check/passed?) checks)))
      (is (= 5 @closed))
      (is (sc/within interrupted #(= 6 @interrupted) sc/patience-ms)))))

(deftest ^{:stratum 0} test-fatal-start-releases-gate-and-preserves-failure
  (testing "given a fatal start and a fatal shutdown → the original failure survives cleanup"
    (let [start-failure (AssertionError. "start failed")
          cleanup-failure (AssertionError. "shutdown failed")
          released (atom nil)
          build (fn [script]
                  (reify protocol/JobRunner
                    (start! [_ _] (throw start-failure))
                    (shutdown! [_]
                      (reset! released (realized? (get-in script [:workflows "blocks" :blocks])))
                      (throw cleanup-failure))))
          failure (try+ (job-runner/check-adapter (assoc fake/shape :build build))
                        (catch Object _ (:throwable &throw-context)))]
      (is (true? @released))
      (is (identical? start-failure (ex-cause failure)))
      (is (identical? cleanup-failure (some-> failure .getSuppressed first ex-cause))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-suite-passes-keepers-and-fails-breakers
  (testing "given a runner that keeps every guarantee, taking queued launches oldest or newest first → all pass"
    (is (= [[check-ids #{} true] [check-ids #{} true]] [(ids #{}) (ids #{:lifo})])))
  (testing "given a runner that breaks one guarantee → the check for it fails, and no workflow is left blocked"
    (doseq [[broken check-id] breakages]
      (let [[_ failed open?] (ids #{broken})]
        (is (= [true true] [(contains? failed check-id) open?]) (str broken))))))
