;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify-test-runners-test
  "Verify counts the tests of runners other than clojure.test.

   The Cargo output was captured from real runs."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.verify :as verify]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private clojure-run
  "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors.\n")

(def ^{:stratum 0} ^:private failing-clojure-run
  "FAIL in (t1) (a_test.clj:3)\nexpected: 1\n\nRan 5 tests containing 10 assertions.\n1 failures, 0 errors.\n")

(def ^{:stratum 0} ^:private cargo-run
  "test result: ok. 7 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n")

(def ^{:stratum 0} ^:private compile-error
  "Syntax error compiling at (a/b.clj:3:1).")

(def ^{:stratum 0} ^:private killed-exit
  "The exit code a shell reports for a process SIGKILL ended."
  137)

(defn- ^{:stratum 0} entered
  "The ctx verify's :enter returns when its test command printed `output` and
   exited with `exit-code`."
  [output exit-code]
  (with-redefs [verify/run-tests! (fn [_ & _] (verify/parse-test-output output exit-code))]
    (verify/enter-verify {:execution/id (random-uuid)
                          :execution/environment-id (random-uuid)
                          :execution/worktree-path "/tmp/test-worktree"
                          :execution/input {:title "Test"}
                          :execution/metrics {:tokens 0 :duration-ms 0}
                          :execution/phase-results {}
                          :phase-config {:phase :verify}})))

(defn- ^{:stratum 0} tests-pass?
  "Whether the :tests-pass gate passes `ctx`."
  [ctx]
  (true? (:passed? (gate/check-gate :tests-pass {} ctx))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private passing-runs
  "[runner output tests-counted] for runs that exited 0."
  [["Cargo in color"
    "test result: \u001b[32mok\u001b[0m. 7 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n"
    7]
   ["Cargo, then clojure.test" (str cargo-run clojure-run) 7]])

(def ^{:stratum 1} ^:private broken-runs
  "[case output] for runs that failed with no test counted as failed."
  [["Cargo, a test binary that crashed"
    (str "test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.01s\n\n"
         "running 1 test\nerror: test failed, to rerun pass `--test crash`\n")]
   ["Cargo, doc tests that did not build" (str cargo-run "error: doctest failed, to rerun pass `--doc`\n")]
   ["Cargo crashed, then clojure.test passed"
    (str cargo-run "error: test failed, to rerun pass `--test crash`\n" clojure-run)]])

(deftest ^{:stratum 1} test-a-compile-error-after-another-runners-summary-is-listed
  (testing "given `cargo test && bb test` whose Clojure code does not compile → the compile error"
    (let [parsed (verify/parse-test-output (str cargo-run compile-error "\n") 1)]
      (is (true? (:uncounted-error? parsed)))
      (is (= [compile-error] (:compile-errors parsed))))))

(deftest ^{:stratum 1} test-printed-text-does-not-hide-a-stopped-clojure-run
  (doseq [exit-code [killed-exit 0]]
    (testing (str "given a clojure.test run stopped after a failure, and exit " exit-code " → that failure")
      (let [parsed (verify/parse-test-output "1 passed in 0.02s\nFAIL in (t1) (a_test.clj:3)\nexpected: 1\n"
                                             exit-code)]
        (is (false? (:passed? parsed)))
        (is (= 1 (:fail-count parsed)))
        (is (= ["t1"] (map :test (:failures parsed))))))))

(deftest ^{:stratum 1} test-the-runner-that-failed-explains-a-failed-run
  (doseq [[given output] [["cargo test && bb test" (str cargo-run failing-clojure-run)]]]
    (testing (str "given " given " with a test failing in the second → that failure is counted")
      (let [parsed (verify/parse-test-output output 1)]
        (is (= 1 (:fail-count parsed)))
        (is (not (:uncounted-error? parsed)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-passing-run-passes-with-its-count
  (doseq [[runner output tests] passing-runs]
    (testing (str "given a passing " runner " run → verify and its gate pass with the tests counted")
      (let [parsed (verify/parse-test-output output 0)
            ctx    (entered output 0)]
        (is (true? (:passed? parsed)))
        (is (= tests (:test-count parsed)))
        (is (= output (:output parsed)) "the output is kept as printed")
        (is (= (messages/t :verify/tests-passed {:pass-count tests})
               (get-in ctx [:phase :result :summary])))
        (is (tests-pass? ctx))))))

(deftest ^{:stratum 2} test-a-clean-count-does-not-hide-a-failed-command
  (doseq [[runner output _] passing-runs]
    (testing (str "given a clean " runner " summary and exit 1 → the run fails outside any test")
      (let [parsed (verify/parse-test-output output 1)]
        (is (false? (:passed? parsed)))
        (is (true? (:uncounted-error? parsed)))
        (is (= 1 (:exit-code parsed)))
        (is (not (tests-pass? (entered output 1))))))))

(deftest ^{:stratum 2} test-a-run-its-runner-calls-failed-does-not-pass
  (doseq [[given output] broken-runs
          [exit-code message] [[1 (messages/t :verify/exited-without-failure {:exit-code 1})]
                               [0 (messages/t :verify/hidden-failure)]]]
    (testing (str "given " given ", and exit " exit-code " → the run fails outside any test")
      (let [parsed (verify/parse-test-output output exit-code)
            ctx    (entered output exit-code)]
        (is (false? (:passed? parsed)))
        (is (true? (:uncounted-error? parsed)))
        (is (= message (get-in ctx [:phase :result :summary])))
        (is (not (tests-pass? ctx)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.verify-test-runners-test))
