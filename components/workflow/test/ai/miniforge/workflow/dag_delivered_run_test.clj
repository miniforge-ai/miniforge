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
(ns ai.miniforge.workflow.dag-delivered-run-test
  "After a DAG whose tasks opened their own pull requests, the run keeps
   them as its own, skips the phases its pipeline marks as work each task
   already did, and ends on a failure instead of redirecting into work it
   could not ship."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.event-stream.interface :as events]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.execution :as execution]
   [ai.miniforge.workflow.execution-dag :as dag]
   [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
   [ai.miniforge.workflow.isolation-test-support :as isolation]
   [ai.miniforge.workflow.phase-event-test-support :as journal]
   [ai.miniforge.workflow.runner-callbacks :as callbacks]
   [ai.miniforge.workflow.runner-events :as publishers]
   [ai.miniforge.workflow.runner-failure-event :as failure-event]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pr-infos
  [{:pr-number 11 :pr-url "https://example.test/pr/11" :branch "task-a"}])

(def ^{:stratum 0} entries
  [{:phase :plan}
   {:phase :implement}
   {:phase :verify :on-fail :implement :skip-after-dag? :one-task}
   {:phase :review :agent :reviewer :on-fail :implement :skip-after-dag? true}
   {:phase :release :agent :releaser :skip-after-dag? true}
   {:phase :done}])

(def ^{:stratum 0} every-task-did-review
  "A pipeline whose first phase after the DAG is one each task did, which
   any run whose tasks opened pull requests skips, governed or not."
  [{:phase :plan}
   {:phase :implement}
   {:phase :review :agent :reviewer :skip-after-dag? true}
   {:phase :done}])

(def ^{:stratum 0} merge-conflict
  "A DAG result's :combined-output when the tasks' branches did not merge."
  (anomaly/anomaly :conflict "task-a and task-b changed the same lines" {}))

(def ^{:stratum 0} verify-anomaly
  (anomaly/anomaly :fault "2 tests failed" {}))

(defn ^{:stratum 0} interceptor
  "The interceptor for pipeline ENTRY. Its :enter records the phase in RAN
   and leaves the phase's status from STATUSES on it (default :completed).
   A status of :throws makes :enter throw, and its :error handler fail the
   phase, as a phase's own handler does past its retry budget."
  [ran statuses entry]
  (let [phase (:phase entry)
        status (get statuses phase :completed)]
    (cond-> {:name phase
             :config entry
             :enter (fn [ctx]
                      (swap! ran conj phase)
                      (when (= :throws status)
                        (throw (ex-info "verify could not start" {:phase phase})))
                      (assoc ctx :phase {:name phase
                                         :status status
                                         :started-at 0
                                         :result (if (= :failed status)
                                                   {:status :error :error {:message "tests failed"}}
                                                   {:status :success :output {}})}))}
      (= :throws status)
      (assoc :error (fn [ctx ex]
                      (assoc ctx :phase {:name phase
                                         :status :failed
                                         :started-at 0
                                         :error {:message (ex-message ex) :data (ex-data ex)}}))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} after-dag
  "A context for PIPELINE (default `entries`) whose plan phase just ran a
   successful DAG with DAG-PR-INFOS, at the phase after :implement.
   CTX-EXTRA is merged into the planned context and DAG-EXTRA into the
   DAG's result."
  ([dag-pr-infos] (after-dag dag-pr-infos {} {}))
  ([dag-pr-infos ctx-extra dag-extra] (after-dag entries dag-pr-infos ctx-extra dag-extra))
  ([pipeline dag-pr-infos ctx-extra dag-extra]
   (let [workflow {:workflow/id :dag-delivered-run
                   :workflow/version "1.0.0"
                   :workflow/pipeline pipeline}
         planned (merge (assoc (context/create-context workflow {:task "Test"} {})
                               :execution/attempt-phase :plan)
                        ctx-extra)]
     (dag/apply-dag-success planned
                            (merge (cond-> {:artifacts [] :metrics {:tokens 0 :cost-usd 0.0 :duration-ms 0}}
                                     (seq dag-pr-infos) (assoc :pr-infos dag-pr-infos))
                                   dag-extra)
                            nil
                            context/transition-to-completed
                            context/transition-to-failed))))

(defn ^{:stratum 1} run-phases
  "Step CTX through the interceptors of PIPELINE (default `entries`) until
   it leaves :running or STEPS run out, with the runner's phase CALLBACKS
   (default none). Returns [ctx phases-entered]."
  ([ctx statuses steps] (run-phases ctx statuses steps {}))
  ([ctx statuses steps callbacks] (run-phases entries ctx statuses steps callbacks))
  ([pipeline-entries ctx statuses steps callbacks]
   (let [ran (atom [])
         pipeline (mapv (partial interceptor ran statuses) pipeline-entries)]
     (loop [ctx ctx n steps]
       (if (or (zero? n) (not= :running (:execution/status ctx)))
         [ctx @ran]
         (recur (execution/execute-phase-step pipeline ctx callbacks context/merge-metrics
                                              context/transition-to-completed
                                              context/transition-to-failed)
                (dec n)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} dag-success-keeps-the-tasks-pull-requests-test
  (testing "the run holds the PRs its DAG tasks opened"
    (is (= pr-infos (:execution/dag-pr-infos (after-dag pr-infos)))))
  (testing "a DAG whose tasks opened none leaves the key out"
    (is (not (contains? (after-dag nil) :execution/dag-pr-infos)))))

(deftest ^{:stratum 2} marked-phases-are-skipped-after-a-dag-test
  (let [start (after-dag pr-infos)
        [result ran] (run-phases start {} 10)]
    (is (= :verify (:execution/current-phase start)))
    (testing "verify runs; review and release are skipped, not entered"
      (is (= [:verify :done] ran))
      (is (= :completed (:execution/status result)))
      (doseq [phase [:review :release]]
        (is (true? (get-in result [:execution/phase-results phase :result :output :skipped]))
            (str phase " is recorded as skipped"))))))

(deftest ^{:stratum 2} skipped-phases-publish-their-completion-test
  (testing "a current event stream admits each skipped phase's completion"
    (journal/with-stream
      (fn [stream _options]
        (with-redefs [publishers/start-phase-heartbeat! (constantly nil)]
          (let [[at-review _] (run-phases (after-dag pr-infos) {} 1)
                published (callbacks/wrap-phase-callbacks stream {})
                [result ran] (run-phases at-review {} 2 published)
                completed (filterv #(= :workflow/phase-completed (:event/type %))
                                   (events/get-events stream))]
            ((:stop-phase-heartbeats! published))
            (is (= :review (:execution/current-phase at-review)))
            (is (= [] ran))
            (is (= :running (:execution/status result)) (pr-str (last (:execution/errors result))))
            (is (= :done (:execution/current-phase result)))
            (is (= [:review :release] (mapv :workflow/phase completed)))
            (doseq [event completed]
              (is (= :skipped (:phase/outcome event)))
              (is (= 0 (:phase/duration-ms event)))
              (is (= [] (:phase/artifacts event))))))))))

(deftest ^{:stratum 2} marked-phases-run-without-a-dag-test
  (testing "the same pipeline enters review and release when no DAG ran"
    (let [workflow {:workflow/id :dag-delivered-run :workflow/version "1.0.0"
                    :workflow/pipeline entries}
          [result ran] (run-phases (context/create-context workflow {:task "Test"} {}) {} 10)]
      (is (= [:plan :implement :verify :review :release :done] ran))
      (is (= :completed (:execution/status result))))))

(deftest ^{:stratum 2} failure-after-delivered-prs-ends-the-run-test
  (testing "a verify failure after the tasks opened PRs fails the run"
    (let [[result ran] (run-phases (after-dag pr-infos) {:verify :failed} 10)
          error (last (:execution/errors result))]
      (is (= [:verify] ran))
      (is (= :failed (:execution/status result)))
      (is (= :dag-delivered-phase-failed (:type error)))
      (is (= :verify (:phase error)))
      (is (= :anomalies.workflow/dag-delivered-phase-failed
             (response/last-anomaly (:execution/response-chain result))))))
  (testing "without delivered PRs the same failure redirects to :implement"
    (let [[result ran] (run-phases (after-dag nil) {:verify :failed} 1)]
      (is (= [:verify] ran))
      (is (= :running (:execution/status result)))
      (is (= :implement (:execution/current-phase result)))
      (is (= 1 (:execution/redirect-count result))))))

(deftest ^{:stratum 2} marked-phases-run-after-a-dag-that-opened-no-prs-test
  (testing "verify fails once, the run's own implement repairs it, then review and release run"
    (let [[repairing _] (run-phases (after-dag nil) {:verify :failed} 1)
          [result ran] (run-phases repairing {} 10)]
      (is (= [:implement :verify :review :release :done] ran))
      (is (= :completed (:execution/status result)))
      (doseq [phase [:review :release]]
        (is (not (get-in result [:execution/phase-results phase :result :output :skipped]))
            (str phase " did its own work"))))))

(deftest ^{:stratum 2} delivered-failure-keeps-the-phase-failure-test
  (testing "the run's failure ends with the phase's reason and keeps its cause and class"
    (let [failed-verify {:name :verify :status :failed
                         :result {:status :error :error {:message "2 tests failed"}
                                  :output verify-anomaly}}
          ctx (assoc-in (after-dag pr-infos) [:execution/phase-results :verify] failed-verify)
          plain (failure-event/data ctx)
          delivered (failure-event/data (dag/record-delivered-failure ctx :verify))]
      (is (str/includes? (get-in delivered [:error :message]) "2 tests failed"))
      (is (str/includes? (get-in delivered [:error :message]) "opened their own pull requests"))
      (is (= verify-anomaly (get-in delivered [:error :anomaly])))
      (is (= (get-in plain [:options :failure/class])
             (get-in delivered [:options :failure/class])))))
  (testing "a phase failed by an exception keeps the class its error data names"
    (let [failed-verify {:name :verify :status :failed
                         :result (response/error (java.net.SocketTimeoutException. "Socket stalled"))}
          ctx (assoc-in (after-dag pr-infos) [:execution/phase-results :verify] failed-verify)
          plain (failure-event/data ctx)
          delivered (failure-event/data (dag/record-delivered-failure ctx :verify))]
      (is (= :failure.class/timeout (get-in plain [:options :failure/class])))
      (is (= :failure.class/timeout (get-in delivered [:options :failure/class])))))
  (testing "a thrown :enter its handler failed keeps the exception as the run's cause"
    (let [[result ran] (run-phases (after-dag pr-infos) {:verify :throws} 10)
          thrown (first (filter #(= :phase-error (:type %)) (:execution/errors result)))
          delivered (failure-event/data result)]
      (is (= [:verify] ran))
      (is (= :failed (:execution/status result)))
      (is (= :dag-delivered-phase-failed (:type (last (:execution/errors result)))))
      (is (some? (:anomaly thrown)))
      (is (= (:anomaly thrown) (get-in delivered [:error :anomaly])))
      (is (str/includes? (get-in delivered [:error :message]) "verify could not start")))))

(deftest ^{:stratum 2} failed-landing-keeps-the-tasks-pull-requests-test
  (testing "a DAG whose combined changes cannot land fails the run and still reports its tasks' PRs"
    (let [result (after-dag pr-infos {} {:combined-output merge-conflict})]
      (is (= :failed (:execution/status result)))
      (is (some #(= :dag-combined-output-failed (:type %)) (:execution/errors result)))
      (is (= pr-infos (:execution/dag-pr-infos result))))))

(deftest ^{:stratum 2} one-task-run-skips-its-own-verify-test
  (testing "given one task's branch with all the landed work and its PR → verify is recorded as skipped, not entered"
    (let [[result ran] (run-phases (after-dag pr-infos {:execution/dag-one-task? true} {}) {} 10)]
      (is (= [:done] ran))
      (is (= :completed (:execution/status result)))
      (is (true? (get-in result [:execution/phase-results :verify :result :output :skipped])))))
  (testing "given the same run whose task opened no PR → verify, review and release run"
    (let [[result ran] (run-phases (after-dag nil {:execution/dag-one-task? true} {}) {} 10)]
      (is (= [:verify :review :release :done] ran))
      (is (= :completed (:execution/status result)))))
  (testing "given a governed run with a one-task DAG landing → verify is refused before it starts, not skipped"
    (let [[result ran] (run-phases (after-dag pr-infos {:execution/dag-one-task? true :execution/mode :governed} {})
                                   {} 10)]
      (is (= [] ran))
      (is (= :failed (:execution/status result)))
      (is (= [:governed-host-read-refused] (mapv :type (:execution/errors result))))
      (is (= :verify (get-in result [:execution/governed-refusal :phase])))
      (is (not (get-in result [:execution/phase-results :verify :result :output :skipped])))))
  (testing "given a governed run, whose tasks do not get its mode → its verify is entered, not skipped"
    (let [ran      (atom [])
          [result] (lifecycle/execute-phase-lifecycle
                    (interceptor ran {} {:phase :verify :skip-after-dag? :one-task})
                    (after-dag pr-infos {:execution/dag-one-task? true :execution/mode :governed} {}))]
      (is (= [:verify] @ran))
      (is (not (get-in result [:phase :result :output :skipped]))))))

(deftest ^{:stratum 2} a-phase-that-ran-ends-the-one-task-skip-test
  (let [run-in-order (fn [before]
                       (let [ran  (atom [])
                             step (fn [ctx entry]
                                    (first (lifecycle/execute-phase-lifecycle (interceptor ran {} entry) ctx)))]
                         (reduce step (after-dag pr-infos {:execution/dag-one-task? true} {})
                                 [before {:phase :verify :skip-after-dag? :one-task}])
                         @ran))]
    (testing "given a phase that ran after the landing, and so may have changed the checkout → verify runs"
      (is (= [:format :verify] (run-in-order {:phase :format}))))
    (testing "given a phase that was itself skipped → verify is still skipped"
      (is (= [] (run-in-order {:phase :format :skip-after-dag? true}))))))

(deftest ^{:stratum 2} test-the-guard-refuses-a-governed-run-before-a-phase-it-would-skip
  (testing "given a governed run at a phase each DAG task did → the phase is refused before it starts, not skipped"
    (let [[result ran] (run-phases every-task-did-review
                                   (after-dag every-task-did-review pr-infos {:execution/mode :governed} {})
                                   {} 10 {})]
      (is (= [] ran))
      (is (= :failed (:execution/status result)))
      (is (= :review (get-in result [:execution/governed-refusal :phase])))
      (is (not (get-in result [:execution/phase-results :review :result :output :skipped]))))))

(use-fixtures :once isolation/with-isolated-host)
