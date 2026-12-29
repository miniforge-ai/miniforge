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
(ns ai.miniforge.phase-software-factory.verify-gate-validation-test
  "Verify's real :enter result through its configured gates, by the two
   calls the workflow's gate step makes: check-gates on the phase's
   canonical :output, then gates->envelope, which denies a nil output as
   :reason/missing-artifact."
  (:require
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.verify :as verify]
   [ai.miniforge.phase-software-factory.verify.output-config :as output-config]
   [ai.miniforge.phase-software-factory.verify.result :as verify-result]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-tests-var
  #'verify/run-tests!)

(def ^{:stratum 0} ^:private passing-run
  "`run-tests!`'s result for a suite whose 5 tests all pass, built with the
   runner's own constructor so the shape matches production."
  (verify-result/summary true 5 5 0 0 "5 tests, 5 assertions, 0 failures"))

(def ^{:stratum 0} ^:private failing-run
  "`run-tests!`'s result for a suite with 2 failing tests of 3."
  (verify-result/summary false 3 3 2 0 "3 tests, 3 assertions, 2 failures"))

(def ^{:stratum 0} ^:private sigkill
  "SIGKILL's signal number, the one the kernel's out-of-memory killer sends."
  9)

(def ^{:stratum 0} ^:private timed-out-message
  "A test runner timeout's message, as `run-tests!` reports it."
  "Verify test runner timed out after 1000ms (cmd: bb test)")

(defn- ^{:stratum 0} complete-with-no-findings
  [& _]
  {:success true :content "[]"})

(defn- ^{:stratum 0} analyze-with-no-violations
  [_client _complete _repo _rule]
  {:status :completed :violations []})

(defn- ^{:stratum 0} gate-decision
  [ctx]
  (let [artifact (response/phase-output (:phase ctx))
        checked  (gate/check-gates (:gates verify/default-config) artifact ctx)]
    (gate/gates->envelope checked (nil? artifact))))

(defn- ^{:stratum 0} tests-pass-error
  "The first error :tests-pass reports on the entered verify `ctx`."
  [ctx]
  (-> (gate/check-gates [:tests-pass] (response/phase-output (:phase ctx)) ctx)
      :failed-gates first :errors first))

(defn- ^{:stratum 0} reason-codes
  [envelope]
  (set (map :reason/code (:envelope/reasons envelope))))

(def ^{:stratum 0} ^:private nothing-to-test-run
  "`run-tests!`'s result for the repo's `bb test` when no project changed
   since the stable tag, parsed by the runner's own parser."
  (verify/parse-test-output "✓ No changed or affected projects since stable\n" 0))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private oom-killed-run
  "`run-tests!`'s result for a run SIGKILL stopped after its namespaces so
   far passed, parsed by the runner's own parser so the shape matches
   production."
  (verify/parse-test-output "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors.\n"
                            (+ output-config/signal-exit-base sigkill)))

(def ^{:stratum 1} ^:private timed-out-run
  "`run-tests!`'s result for a run that timed out."
  (assoc (verify-result/test-error-result timed-out-message) :timed-out? true))

(defn- ^{:stratum 1} verify-ctx
  []
  ;; A judge that finds nothing: without semantic wiring, :policy-verify's
  ;; acting rules fail closed and hide the decision under test.
  {:llm-client               ::stub-client
   :complete-fn              complete-with-no-findings
   :semantic-analyze-fn      analyze-with-no-violations
   :execution/id             (random-uuid)
   :execution/environment-id (random-uuid)
   :execution/worktree-path  "/tmp/verify-gate-validation"
   :execution/input          {:title "Verify gates" :description "test"}
   :execution/metrics        {:tokens 0 :duration-ms 0}
   :phase-config             {:phase :verify}})

(defn- ^{:stratum 1} entered-verify
  [ctx test-results]
  (with-redefs-fn
    {run-tests-var (fn [_ & _opts] test-results)}
    (fn [] (verify/enter-verify ctx))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} passing-tests-are-allowed-test
  (testing "given passing tests in a checkout at its repository's top → verify's own gates allow it"
    (let [dir (str (fs/create-temp-dir {:prefix "mf-verify-gates-"}))]
      (try
        (shell/sh "git" "init" "-q" dir)
        (let [ctx      (entered-verify (assoc (verify-ctx) :execution/worktree-path dir) passing-run)
              envelope (gate-decision ctx)]
          (is (= {:verify/tests-passed? true}
                 (response/phase-output (:phase ctx)))
              "verify's canonical output is its test verdict")
          (is (not (contains? (reason-codes envelope) :reason/missing-artifact)))
          (is (gate/decision-allowed? envelope)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} failing-tests-are-denied-for-the-failure-test
  (testing "given failing tests → denied for the failures, not for a missing
            artifact"
    (let [ctx      (entered-verify (verify-ctx) failing-run)
          envelope (gate-decision ctx)]
      (is (= {:verify/tests-passed? false}
             (response/phase-output (:phase ctx))))
      (is (not (contains? (reason-codes envelope) :reason/missing-artifact)))
      (is (not (gate/decision-allowed? envelope))))))

(deftest ^{:stratum 2} a-run-that-failed-outside-any-test-is-denied-for-its-cause-test
  (testing "given a run SIGKILL stopped after clean namespaces → denied with
            verify's signal message, not as \"1 test failed\""
    (let [ctx   (entered-verify (verify-ctx) oom-killed-run)
          error (tests-pass-error ctx)
          exit  (+ output-config/signal-exit-base sigkill)]
      (is (= :verify-error (:type error)))
      (is (= (messages/t :verify/killed-by-signal {:exit-code exit :signal sigkill})
             (:message error)))
      (is (= [] (:failures error)))))
  (testing "given a timed-out run → denied with its timeout message"
    (let [error (tests-pass-error (entered-verify (verify-ctx) timed-out-run))]
      (is (= :verify-error (:type error)))
      (is (= timed-out-message (:message error))))))

(deftest ^{:stratum 2} an-already-done-claim-needs-a-test-that-ran-test
  (testing "given an already-done claim and a runner that ran nothing →
            denied as untested"
    (let [ctx   (assoc-in (verify-ctx) [:execution/phase-results :implement :result :status]
                          :already-implemented)
          error (tests-pass-error (entered-verify ctx nothing-to-test-run))]
      (is (= :claim-untested (:type error)))))
  (testing "given an already-done claim and tests that passed → :tests-pass allows it"
    (let [ctx (assoc-in (verify-ctx) [:execution/phase-results :implement :result :status]
                        :already-implemented)]
      (is (nil? (tests-pass-error (entered-verify ctx passing-run))))))
  (testing "given no claim and a runner that ran nothing → :tests-pass allows it"
    (is (nil? (tests-pass-error (entered-verify (verify-ctx) nothing-to-test-run))))))
