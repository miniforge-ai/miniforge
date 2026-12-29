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
(ns ai.miniforge.agent-environment.readiness-conformance-test
  (:require
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} outcomes
  "Each check's outcome for `make-provider`, its runs counted by `checks-run`, `fake/checks` unless given,
   with any other suite `options`."
  [make-provider & [checks-run options]]
  (into {} (map (juxt :check/id :check/outcome))
        (env/run-readiness-conformance (merge {:make-provider make-provider :checks-run (or checks-run fake/checks)}
                                              options))))

(defn- ^{:stratum 0} suite-within
  "The suite's results for `make-provider`, or `fx/no-answer` when it has not finished within `ms`."
  [ms make-provider]
  (fx/on-time (fx/within ms #(env/run-readiness-conformance {:make-provider make-provider :checks-run fake/checks}))))

(defn- ^{:stratum 0} by-id
  "The suite's `results` by check id; none when it did not finish."
  [results]
  (into {} (map (juxt :check/id identity)) (when (sequential? results) results)))

(defn- ^{:stratum 0} detail-of
  "Check `id`'s outcome and the detail under `k`."
  [results id k]
  ((juxt :check/outcome (comp k :check/detail)) (get results id)))

(defn- ^{:stratum 0} ignoring-budget
  "Waits, whatever budget it was given, until its thread is interrupted, then returns as if it had kept it."
  [& _]
  (try @(promise) (catch InterruptedException _ nil)))

(defn- ^{:stratum 0} hung
  "Waits until its thread is interrupted, then throws as a blocking call does."
  [_ms]
  @(promise))

(defn- ^{:stratum 0} hung-when-cut-short
  "A `:fake/wait!` for calls that take `takes-ms`: a wait that long or longer returns at once; a shorter
   one, a call cut short by its budget, waits until its thread is interrupted."
  [takes-ms]
  (fn [ms] (when (< ms takes-ms) @(promise))))

(defn- ^{:stratum 0} never-returning
  "Never returns: an interrupt is swallowed and the wait starts again."
  []
  (loop [] (when-not (try @(promise) (catch InterruptedException _ false)) (recur))))

(defn- ^{:stratum 0} sleep-check-as
  "`world/checking!`, with the suite's `sleep` check run as `(run state target check)` instead."
  [run]
  (let [checking world/checking!]
    (fn [state target observed-fn exec-fn check timeout-ms]
      (if (= :conformance-sleep (:check/name check))
        (run state target check)
        (checking state target observed-fn exec-fn check timeout-ms)))))

(defn- ^{:stratum 0} serving-the-absent-service
  "A fake whose environments have the Service the suite's failing check names."
  []
  (env/fake-provider {:fake/observed-fn #(assoc % :observed/services [{:service/name "mf-conformance-absent"
                                                                       :service/ports #{80}
                                                                       :service/ready-endpoints #{"absent-0"}}])}))

(deftest ^{:stratum 0} test-fake-provider-passes-the-readiness-suite
  (doseq [{:check/keys [id outcome detail]} (env/run-readiness-conformance {:make-provider env/fake-provider
                                                                            :checks-run fake/checks})]
    (is (= :check/passed outcome) (str id " " detail))))

(deftest ^{:stratum 0} test-a-suite-without-a-run-count-that-sees-fails-the-uid-check
  (with-redefs [fx/exec-timeout-ms 300]
    (doseq [checks-run [nil (constantly [])]]
      (is (= [:check/failed :check/failed]
             ((juxt :check/readiness-port-refuses-another-uid :check/readiness-interrupt-unseen)
              (into {} (map (juxt :check/id :check/outcome))
                    (env/run-readiness-conformance {:make-provider env/fake-provider :checks-run checks-run}))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-within-answers-or-interrupts-at-its-bound
  (let [interrupted (promise)
        daemon (promise)]
    (testing "given a call that returns in time → its value; one that throws → the throw, thrown again"
      (is (= {:within/ended :within/returned :within/value 3} (fx/within 1000 #(+ 1 2))))
      (is (= 3 (fx/on-time (fx/within 1000 #(+ 1 2)))))
      (is (thrown? IllegalStateException (fx/on-time (fx/within 1000 #(throw (IllegalStateException. "no")))))))
    (testing "given a call still running at the bound → interrupted on its daemon thread, its late answer no answer"
      (let [ended (fx/within 50 #(do (deliver daemon (.isDaemon (Thread/currentThread)))
                                     (try @(promise) (catch InterruptedException _ (deliver interrupted true) :late))))]
        (is (= {:within/ended :within/interrupted :within/value :late} ended))
        (is (= fx/no-answer (fx/on-time ended)))
        (is (= [true true] [(deref daemon 1000 false) (deref interrupted 1000 false)]))))
    (testing "given a call that ignores the interrupt → no answer after the interrupt's wait"
      (with-redefs [fx/interrupt-answer-ms 50]
        (is (= {:within/ended :within/interrupted :within/value fx/no-answer} (fx/within 50 never-returning)))))
    (testing "given its caller interrupted → the call's thread is interrupted too, and the interrupt thrown on"
      (let [started (promise)
            inner (promise)
            outer (promise)
            waiting (fn [] (deliver started true) (try @(promise) (catch InterruptedException _ (deliver inner true))))
            calling #(deliver outer (try (fx/within 10000 waiting) (catch InterruptedException _ :thrown)))
            caller (doto (Thread. ^Runnable calling) (.setDaemon true) .start)]
        (deref started 1000 nil)
        (.interrupt caller)
        (is (= [:thrown true] [(deref outer 1000 nil) (deref inner 1000 nil)]))))))

(deftest ^{:stratum 1} test-a-provider-without-the-port-or-reaching-an-absent-service-fails
  (is (= {:check/judge-reads-state-and-runs-checks :check/failed :check/readiness-port-refuses-another-uid :check/failed
          :check/readiness-observe-bounded :check/failed :check/readiness-interrupt-unseen :check/failed
          :check/readiness-check-bounded :check/failed
          :check/receipts-valid-and-unqualified :check/passed :check/cleanup-confirmed :check/passed}
         (outcomes #(faults/counting (env/fake-provider) (atom {}) (atom {})))))
  (is (= :check/failed (:check/judge-reads-state-and-runs-checks (outcomes serving-the-absent-service)))))

(deftest ^{:stratum 1} test-a-port-that-runs-a-check-for-another-uid-fails
  (with-redefs [world/checking! (fn [_ _ _ _ check _] {:result/check (:check/name check) :result/exit-code 0})]
    (is (= :check/failed (:check/readiness-port-refuses-another-uid (outcomes env/fake-provider))))))

(deftest ^{:stratum 1} test-a-port-that-refuses-every-target-fails-the-uid-check
  (is (= :check/failed (:check/readiness-port-refuses-another-uid
                        (outcomes #(env/fake-provider {:fake/observed-fn (fn [_] (world/missing {}))}))))))

(deftest ^{:stratum 1} test-a-port-that-runs-a-check-before-refusing-another-uid-fails
  (let [checking! world/checking!]
    (with-redefs [world/checking! (fn [state target observed-fn exec-fn check timeout-ms]
                                    (let [uid (get-in @state [(:target/namespace target) :uid])
                                          ran (checking! state (assoc target :target/uid uid) observed-fn exec-fn check
                                                         timeout-ms)]
                                      (if (= uid (:target/uid target)) ran (world/missing target))))]
      (is (= :check/failed (:check/readiness-port-refuses-another-uid (outcomes env/fake-provider)))))))

(deftest ^{:stratum 1} test-a-port-that-takes-a-malformed-target-for-its-environment-fails
  (doseq [[label live] [["a target without a UID, as any UID"
                         (fn [world target] (let [space (get world (:target/namespace target))]
                                              (when (and space (contains? #{nil (:uid space)} (:target/uid target)))
                                                space)))]
                        ["a target without a namespace, found by its UID"
                         (fn [world target] (if-let [space (get world (:target/namespace target))]
                                              (when (= (:target/uid target) (:uid space)) space)
                                              (some #(when (= (:target/uid target) (:uid %)) %) (vals world))))]
                        ["a target holding keywords, read by name"
                         (fn [world target] (let [space (get world (some-> (:target/namespace target) name))]
                                              (when (and space (= (some-> (:target/uid target) name) (:uid space)))
                                                space)))]]]
    (with-redefs [world/live live]
      (is (= :check/failed (:check/readiness-port-refuses-another-uid (outcomes env/fake-provider))) label))))

(deftest ^{:stratum 1} test-a-port-whose-answer-for-another-uid-may-still-run-fails-the-uid-check
  (let [checking! world/checking!]
    (with-redefs [world/checking! (fn [state target & more]
                                    (if (world/live @state target)
                                      (apply checking! state target more)
                                      (anomaly/anomaly :timeout "unseen" {:call/may-still-run? true})))]
      (is (= :check/failed (:check/readiness-port-refuses-another-uid (outcomes env/fake-provider)))))))

(deftest ^{:stratum 1} test-a-failed-acquire-fails-every-readiness-check
  (is (= {:check/judge-reads-state-and-runs-checks :check/failed :check/readiness-port-refuses-another-uid :check/failed
          :check/readiness-observe-bounded :check/failed :check/readiness-interrupt-unseen :check/failed
          :check/readiness-check-bounded :check/failed}
         (select-keys (outcomes #(env/fake-provider {:fake/fail-step :step/workload}))
                      [:check/judge-reads-state-and-runs-checks :check/readiness-port-refuses-another-uid
                       :check/readiness-observe-bounded :check/readiness-interrupt-unseen
                       :check/readiness-check-bounded]))))

(deftest ^{:stratum 1} test-a-check-whose-interrupt-breaks-the-port-promise-fails
  (doseq [[label interrupted]
          [["reported stopped" (fn [reason _] (.interrupt (Thread/currentThread))
                                 (anomaly/sub-anomaly :unavailable reason "stopped" {}))]
           ["the flag left clear" (fn [reason data] (anomaly/sub-anomaly :unavailable reason "interrupted" data))]
           ["another anomaly" (fn [_ data] (.interrupt (Thread/currentThread))
                                (anomaly/anomaly :unavailable "interrupted" data))]]]
    (with-redefs [world/interrupted interrupted]
      (is (= :check/failed (:check/readiness-interrupt-unseen (outcomes env/fake-provider))) label))))

(deftest ^{:stratum 1} test-the-interrupt-waits-until-the-check-is-seen-running
  (let [looks (atom {})
        gates (atom {})
        gate #(get (swap! gates update % (fn [g] (or g (promise)))) %)
        counted (fn [p ns] (when (= 2 (get (swap! looks update (:state p) (fnil inc 0)) (:state p)))
                             (deliver (gate (:state p)) true))
                  (fake/checks p ns))
        checking world/checking!]
    (testing "given a provider that answers an interrupt before its check starts as nothing run → it passes"
      (with-redefs [world/checking! (fn [state target observed-fn exec-fn check timeout-ms]
                                      (if (and (= :conformance-sleep (:check/name check))
                                               (not (try @(gate state) (catch InterruptedException _ false))))
                                        (anomaly/anomaly :interrupted "not run" {})
                                        (checking state target observed-fn exec-fn check timeout-ms)))]
        (is (= :check/passed (:check/readiness-interrupt-unseen (outcomes env/fake-provider counted))))))))

(deftest ^{:stratum 1} test-a-provider-whose-every-check-fails-fails-the-judge-check
  (with-redefs [controller/pause (constantly true)]
    (is (= :check/failed (:check/judge-reads-state-and-runs-checks
                          (outcomes #(env/fake-provider {:fake/exec-fn (constantly {:exec/exit 1 :exec/stdout ""
                                                                                    :exec/stderr ""})})))))))

(deftest ^{:stratum 1} test-a-provider-whose-read-or-check-overruns-a-short-budget-fails
  (let [now (atom 0)
        overrunning #(env/fake-provider {:fake/observe-ms 1500 :fake/wait! (fn [_] (swap! now + 1500))})]
    (is (= [:check/failed :check/failed]
           ((juxt :check/readiness-observe-bounded :check/readiness-check-bounded)
            (outcomes overrunning nil {:clock-ms #(deref now)}))))))

(deftest ^{:stratum 1} test-a-check-that-does-not-time-out-at-its-budget-fails-the-bounded-check
  (is (= [:check/failed {:result/check :conformance-sleep :result/exit-code 0}]
         (detail-of (by-id (suite-within 20000 #(env/fake-provider {:fake/exec-fn world/echo})))
                    :check/readiness-check-bounded :answer))))

(deftest ^{:stratum 1} test-a-port-whose-read-never-returns-fails-within-the-bounds
  (with-redefs [fx/slack-ms 100]
    (testing "given a read or command check cut short by its budget that never returns → each fails at its bound"
      (let [takes-ms (inc fx/short-budget-ms)
            results (by-id (suite-within 10000 #(env/fake-provider {:fake/observe-ms takes-ms
                                                                    :fake/wait! (hung-when-cut-short takes-ms)})))]
        (is (= [:check/failed fx/no-answer] (detail-of results :check/readiness-observe-bounded :answer)))
        (is (= [:check/failed fx/no-answer] (detail-of results :check/readiness-check-bounded :answer))))))
  (with-redefs [fx/check-answer-ms 500 fx/slack-ms 100]
    (let [results (by-id (suite-within 10000 #(env/fake-provider {:fake/observe-ms 1 :fake/wait! hung})))]
      (testing "given checks that wait on a read that never returns → each fails at the suite's bound on a check"
        (is (= [[:check/failed {:no-answer-ms 500}] [:check/failed {:no-answer-ms 500}]]
               (map (comp (juxt :check/outcome :check/detail) results)
                    [:check/judge-reads-state-and-runs-checks :check/readiness-port-refuses-another-uid]))))
      (testing "given those calls still running → every environment is still released"
        (is (= :check/passed (:check/outcome (:check/cleanup-confirmed results))))))))

(deftest ^{:stratum 1} test-a-check-that-never-returns-fails-the-interrupt-check-at-its-bound
  (with-redefs [fx/interrupt-answer-ms 200]
    (let [never (fn [{[program] :exec/argv :as command}]
                  (if (= "sleep" program) (never-returning) (world/echo command)))
          results (suite-within 10000 #(env/fake-provider {:fake/exec-fn never}))
          interrupted (some #(when (= :check/readiness-interrupt-unseen (:check/id %)) %)
                            (when (sequential? results) results))]
      (is (= [:check/failed :no-answer] [(:check/outcome interrupted) (get-in interrupted [:check/detail :result])])))))

(deftest ^{:stratum 1} test-a-deprovision-that-never-returns-fails-each-check-at-the-cleanup-bound
  (with-redefs [fx/cleanup-budget-ms 300 fx/interrupt-answer-ms 200 world/delete (fn [& _] (never-returning))]
    (let [results (by-id (suite-within 30000 env/fake-provider))
          bound (+ 300 fx/slack-ms)]
      (testing "given a deprovision! that never returns → the suite finishes, each check failed at the bound"
        (is (= (repeat 5 [:check/failed bound])
               (map #(detail-of results % :cleanup/no-answer-ms)
                    [:check/judge-reads-state-and-runs-checks :check/readiness-port-refuses-another-uid
                     :check/readiness-observe-bounded :check/readiness-check-bounded
                     :check/readiness-interrupt-unseen]))))
      (testing "given the bounded check's command timed out first → its answer kept beside the cleanup's"
        (is (= {:result/check :conformance-sleep :result/timed-out? true}
               (get-in results [:check/readiness-check-bounded :check/detail :answer]))))
      (testing "given no cleanup answered → none confirmed"
        (is (= [:check/failed 5] (detail-of results :check/cleanup-confirmed :unconfirmed)))))))

(deftest ^{:stratum 1} test-a-port-that-ignores-its-budget-fails-each-check-that-had-to-interrupt-it
  (with-redefs [fx/slack-ms 100 fx/exec-timeout-ms 300 fx/declared-timeout-seconds 1 fx/interrupt-answer-ms 200]
    (testing "given reads and sleeps that run until interrupted, then answer as if on time → each bounded call fails"
      (let [results (by-id (suite-within 20000 #(env/fake-provider {:fake/observe-ms 1 :fake/wait! ignoring-budget})))]
        (is (= [[:check/failed fx/no-answer] [:check/failed fx/no-answer]
                [:check/failed fx/no-answer] [:check/failed fx/no-answer] [:check/passed nil]]
               [(detail-of results :check/judge-reads-state-and-runs-checks :ready)
                (detail-of results :check/readiness-port-refuses-another-uid :state)
                (detail-of results :check/readiness-observe-bounded :answer)
                (detail-of results :check/readiness-check-bounded :answer)
                (detail-of results :check/cleanup-confirmed :none)]))))
    (testing "given commands that run until interrupted, then exit 0 → each check that runs one fails"
      (let [late (fn [command] (ignoring-budget) (world/echo command))
            results (by-id (suite-within 20000 #(env/fake-provider {:fake/exec-fn late})))]
        (is (= [[:check/failed fx/no-answer] [:check/failed fx/no-answer]
                [:check/passed] [:check/failed fx/no-answer] [:check/passed nil]]
               [(detail-of results :check/judge-reads-state-and-runs-checks :ready)
                (detail-of results :check/readiness-port-refuses-another-uid :checked-own)
                [(:check/outcome (:check/readiness-observe-bounded results))]
                (detail-of results :check/readiness-check-bounded :answer)
                (detail-of results :check/cleanup-confirmed :none)]))))))

(deftest ^{:stratum 1} test-an-interrupt-that-proves-nothing-in-flight-fails-the-interrupt-check
  (let [recorded (fn [state target check]
                   (swap! state update-in [(:target/namespace target) :checks] (fnil conj []) check))
        interrupted #(world/interrupted :anomalies.agent-environment/check-interrupted {:call/may-still-run? true})
        blocked (fn [] (try @(promise) (catch InterruptedException _ (interrupted))))
        caller (atom nil)
        joined (fn [p namespace] (let [seen (fake/checks p namespace)] (some-> ^Thread @caller (.join 1000)) seen))]
    (doseq [[label run make-provider checks-run before-interrupt]
            [["given the expected answer without the probe run → it fails"
              (fn [_ _ _] (blocked)) env/fake-provider fake/checks {:acquired? true :running? false :unanswered? true}]
             ["given an answer complete before the interrupt → it fails"
              (fn [state target check]
                (reset! caller (Thread/currentThread))
                (recorded state target check)
                (interrupted))
              env/fake-provider joined {:acquired? true :running? true :unanswered? false}]
             ["given a check run with nothing acquired → it fails"
              (fn [state target check] (recorded state target check) (blocked))
              #(env/fake-provider {:fake/fail-step :step/workload}) fake/checks
              {:acquired? false :running? true :unanswered? true}]]]
      (with-redefs [world/checking! (sleep-check-as run) fx/exec-timeout-ms 300]
        (is (= [:check/failed before-interrupt]
               (detail-of (by-id (env/run-readiness-conformance {:make-provider make-provider :checks-run checks-run}))
                          :check/readiness-interrupt-unseen :before-interrupt))
            label)))))

(deftest ^{:stratum 1} test-a-check-that-starts-late-within-its-budget-passes-the-interrupt-check
  (let [checking world/checking!
        held (promise)
        start (promise)
        reads (atom 0)
        late-reads 50 ; past the 40 polls the old 200 ms cutoff allowed at `fx/start-poll-ms`
        counted (fn [p namespace-name]
                  (when (and (realized? held) (= late-reads (swap! reads inc))) (deliver start true))
                  (fake/checks p namespace-name))]
    (with-redefs [world/checking! (fn [state target observed-fn exec-fn check timeout-ms]
                                    (when (and (= :conformance-sleep (:check/name check))
                                               (= fx/exec-timeout-ms timeout-ms))
                                      (deliver held true)
                                      @start)
                                    (checking state target observed-fn exec-fn check timeout-ms))]
      (testing "given the interrupt check's command held until the suite has looked for it 50 times → passed"
        (is (= :check/passed (:check/readiness-interrupt-unseen (outcomes env/fake-provider counted))))
        (is (= [true true] [(realized? held) (realized? start)]) "the hold happened, then the release")))))
