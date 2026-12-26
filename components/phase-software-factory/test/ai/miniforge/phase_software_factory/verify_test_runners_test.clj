;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify-test-runners-test
  "Verify counts the tests of runners other than clojure.test.

   The pytest and Cargo output was captured from real runs. The Jest, Vitest,
   Go and Maven lines follow what each project's own reporter source prints."
  (:require
   [clojure.string :as str]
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

(def ^{:stratum 0} ^:private empty-cargo-run
  "test result: ok. 0 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n")

(def ^{:stratum 0} ^:private clojure-failure
  "What clojure.test prints for a failed test, before its summary."
  "FAIL in (t1) (a_test.clj:3)\nexpected: 1\n")

(def ^{:stratum 0} ^:private cargo-crash
  "What Cargo prints when a test binary crashes. It goes to stderr, which verify
   reads after stdout unless the command joins the two."
  "error: test failed, to rerun pass `--test crash`\n")

(def ^{:stratum 0} ^:private compile-error
  "Syntax error compiling at (a/b.clj:3:1).")

(def ^{:stratum 0} ^:private printed-failure
  "A line that a test printed, not a runner."
  "1 failed in 0.02s\n")

(def ^{:stratum 0} ^:private killed-exit
  "The exit code a shell reports for a process SIGKILL ended."
  137)

(def ^{:stratum 0} ^:private failing-runs
  "[runner output exit-code failures errors] for runs with a failing test."
  [["pytest"
    (str "FAILED test_fail.py::test_x - assert 1 == 2\nERROR test_fail.py::test_y - RuntimeError: boom\n"
         "==================== 1 failed, 1 xfailed, 1 error in 0.02s =====================\n")
    1 1 1]
   ["pytest, broken import"
    (str "!!!!!!!!!!!!!!!!!!!! Interrupted: 1 error during collection !!!!!!!!!!!!!!!!!!!!\n"
         "=============================== 1 error in 0.05s ===============================\n")
    2 0 1]
   ["Jest" "Test Suites: 1 failed, 1 passed, 2 total\nTests:       1 failed, 2 passed, 3 total\n" 1 1 0]
   ["Vitest" " Test Files  1 failed (1)\n      Tests  2 failed | 1 passed (3)\n" 1 2 0]
   ["go test"
    (str "--- FAIL: TestA (0.00s)\n    a_test.go:7: boom\nFAIL\nFAIL\tacme/pay\t0.012s\n"
         "ok  \tacme/web\t0.010s\nFAIL\n")
    1 1 0]
   ["Maven" "[ERROR] Tests run: 3, Failures: 1, Errors: 1, Skipped: 0\n[INFO] BUILD FAILURE\n" 1 1 1]])

(def ^{:stratum 0} ^:private untested-runs
  "[case output] for runs that exited 0 without running a test."
  [["pytest skipped every test" "============================== 1 skipped in 0.01s =====\n"]
   ["pytest expected every test to fail, so may have run none" "=== 1 xfailed in 0.01s ===\n"]
   ["pytest skipped a test because it had `nothing to test`"
    "SKIPPED [1] test_a.py:3: nothing to test\n1 skipped in 0.01s\n"]
   ["pytest skipped tests whose reasons, and a test's print, quote other runners"
    (str "1 passed in 0.01s on the previous attempt\nok  \tsetup complete\n--- PASS: the thing\n"
         "Expected: 2 passed in 0.01s\n[info]: 2 passed in 0.01s\n[INFO]: 2 passed in 0.01s\nunit test: 2 passed in 0.01s\nFAIL\tx --- PASS: y\n"
         "SKIPPED [1] a.py:3: Tests: 2 passed, 2 total\n"
         "SKIPPED [1] a.py:4:       Tests  2 passed (2)\n"
         "SKIPPED [1] a.py:5: Tests run: 2, Failures: 0, Errors: 0, Skipped: 0\n"
         "SKIPPED [1] a.py:6: test result: ok. 2 passed; 0 failed\n4 skipped in 0.01s\n")]
   ["Jest skipped every test" "Tests:       2 skipped, 2 total\n"]
   ["go test -v skipped every test" "--- SKIP: TestC (0.00s)\nPASS\nok  \tacme/pay\t0.012s\n"]
   ["go test -v skipped every test in two workspaces at once"
    (str "docs:test: nothing to test\na:test: --- SKIP: TestA (0.00s)\nb:test: --- SKIP: TestB (0.00s)\n"
         "a:test: ok  \tacme/a\t0.01s\nb:test: ok  \tacme/b\t0.01s\n")]
   ["go test matched no test" "ok  \tacme/pay\t0.012s [no tests to run]\n"]
   ["go test in one directory matched no test"
    "setup testing: warning: no tests to run\nPASS\nok  \tacme/pay\t0.012s\n"]
   ["go test found no test files" "?   \tacme/pay\t[no test files]\n"]
   ["Maven skipped every test" "[WARNING] Tests run: 2, Failures: 0, Errors: 0, Skipped: 2\n"]])

(def ^{:stratum 0} ^:private unreadable-runs
  "[case output] that no runner's summary matches."
  [["prose about tests" "All 12 tests passed, 3 packages in 0.5s\n"]
   ["a line shaped like pytest's" "3 packages in 0.50s\n"]
   ["pytest -qq and its skip reason" "SKIPPED [1] test_a.py:3: nothing to test\n"]
   ["a Maven class line without the totals"
    "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.05 s -- in acme.ATest\n"]])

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
  [["pytest"
    (str "test_pass.py ..s                                    [100%]\n\n"
         "========================= 2 passed, 1 skipped in 0.01s =========================\n")
    2]
   ["pytest -q" "..s                              [100%]\n2 passed, 1 skipped in 0.00s\n" 2]
   ["pytest --color=yes"
    (str "\u001b[32m========================= \u001b[32m\u001b[1m2 passed\u001b[0m, "
         "\u001b[33m1 skipped\u001b[0m\u001b[32m in 0.02s\u001b[0m\u001b[32m =========\u001b[0m\n")
    2]
   ["pytest, over a minute" "=== 40 passed, 3 warnings in 90061.21s (1 day, 1:01:01) ===\n" 40]
   ["pytest, expected failures" "=== 1 passed, 1 xfailed, 1 xpassed in 0.02s ===\n" 2]
   ["pytest 4" "=== 3 passed in 0.12 seconds ===\n" 3]
   ["pytest whose test prints a banner" "!!! setup complete !!!\n=== 2 passed in 0.01s ===\n" 2]
   ["Jest"
    (str "PASS ./sum.test.js\n\nTest Suites: 1 passed, 1 total\n"
         "Tests:       1 skipped, 2 todo, 5 passed, 8 total\n"
         "Snapshots:   0 total\nTime:        0.5 s\nRan all test suites.\n")
    5]
   ["six workspaces"
    (str "docs:test: 3 links\nweb:test: Tests:       3 passed, 3 total\npackages/api test: Tests:       4 passed, 4 total\n"
         "[@acme/ui]: Tests:       1 passed, 1 total\n\u001b[36mapi:test:unit: \u001b[0m=== 2 passed in 0.01s ===\n"
         "clj:test: Ran 5 tests containing 10 assertions.\nclj:test: 0 failures, 0 errors.\n"
         "pay:test: [INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0\n")
    20]
   ["pytest whose tests quote other runners' failures"
    (str "saw Test Suites: 1 failed, 1 total\nTest Suites: 1 failed\nsaw  Test Files  1 failed (1)\n"
         "saw [INFO] BUILD FAILURE\n--- FAIL: the thing\nFAIL\ta/b\t3 of --- FAIL: 4\n=== 2 passed in 0.01s ===\n")
    2]
   ["Vitest"
    " Test Files  1 passed (1)\n      Tests  3 passed | 1 expected fail | 1 skipped (5)\n   Start at  10:00:00\n"
    4]
   ["go test -v"
    (str "=== RUN   TestA\nFAIL\tprinted/by-a-test\n=== RUN   TestA/sub\n--- PASS: TestA (0.00s)\n"
         "    --- PASS: TestA/sub (0.00s)\n=== RUN   TestB\n--- PASS: TestB (0.00s)\n"
         "=== RUN   TestC\n--- SKIP: TestC (0.00s)\nPASS\nok  \tacme/pay\t0.012s\n")
    2]
   ["Maven, two modules"
    (str "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.05 s -- in acme.ATest\n"
         "mail subject: BUILD FAILURE\n[INFO] \n[INFO] Results:\n[INFO] \n"
         "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0\n[INFO] \n"
         "[WARNING] Tests run: 5, Failures: 0, Errors: 0, Skipped: 1\n[INFO] BUILD SUCCESS\n")
    7]
   ["Maven with a flaky test" "[WARNING] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Flakes: 1\r\n" 4]
   ["Cargo in color"
    "test result: \u001b[32mok\u001b[0m. 7 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n"
    7]
   ["Cargo, then clojure.test" (str cargo-run clojure-run) 12]
   ["clojure.test, then pytest" (str clojure-run "=== 2 passed in 0.01s ===\n") 7]
   ["clojure.test whose test prints Cargo's error" (str cargo-crash clojure-run) 5]
   ["Cargo whose test prints Cargo's error" (str "running 7 tests\n" cargo-crash "now running 1 test\n" cargo-run) 7]
   ["clojure.test whose test prints a workspace's failure" (str "web:test: " printed-failure clojure-run) 5]
   ["Cargo with no tests, then pytest" (str empty-cargo-run "=== 10 passed in 0.10s ===\n") 10]
   ["pytest, then Cargo with no tests" (str "=== 10 passed in 0.10s ===\n" empty-cargo-run) 10]
   ["Cargo whose test prints a clojure.test failure" (str clojure-failure cargo-run) 7]
   ["pytest, then Jest" "=== 2 passed in 0.01s ===\nTests:       5 passed, 5 total\n" 7]
   ["pytest, then a linter" "=== 2 passed in 0.01s ===\n0 failures, 0 errors.\nTotal Errors 1 error, fixed\n" 2]])

(def ^{:stratum 1} ^:private broken-runs
  "[case output] for runs that failed with no test counted as failed."
  [["pytest, a plugin that crashed" "INTERNALERROR> RuntimeError: boom\n\n=== 2 passed in 0.02s ===\n"]
   ["pytest, stopped by a test"
    "!!!!!!!!!!!! _pytest.outcomes.Exit: db is down !!!!!!!!!!!!!\n=== 1 passed in 0.02s ===\n"]
   ["pytest, stopped from the keyboard" "!!!! KeyboardInterrupt !!!!\n=== 1 passed in 0.02s ===\n"]
   ["pytest, stopped by a plugin" "!!!! Interrupted: disk is full !!!!\n=== 1 passed in 0.02s ===\n"]
   ["pytest, then a Jest suite that did not load"
    "=== 2 passed in 0.01s ===\nTest Suites: 1 failed, 1 total\nTests:       0 total\n"]
   ["Cargo passed, then a Jest suite did not load"
    (str cargo-run "Test Suites: 1 failed, 1 total\nTests:       0 total\nsee test result: above\n")]
   ["go test, broken build" "ok  \tacme/web\t0.010s\nFAIL\tacme/pay [build failed]\nFAIL\n"]
   ["go test -v, broken build"
    "--- PASS: TestA (0.00s)\nPASS\nok  \tacme/web\t0.010s\nFAIL\tacme/pay [build failed]\nFAIL\n"]
   ["Jest, a suite that did not load" "Test Suites: 1 failed, 1 passed, 2 total\nTests:       2 passed, 2 total\n"]
   ["Vitest, a file that did not load" " Test Files  1 failed | 1 passed (2)\n      Tests  2 passed (2)\n"]
   ["Vitest, an unhandled error" " Test Files  1 passed (1)\n      Tests  2 passed (2)\n     Errors  1 error\n"]
   ["Maven, a later module that did not compile"
    "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD FAILURE\n"]
   ["Cargo, a test binary that crashed"
    (str "test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.01s\n\n"
         "running 1 test\n" cargo-crash)]
   ["Cargo crashed before any summary, then pytest passed"
    (str "running 1 test\n=== 2 passed in 0.01s ===\n" cargo-crash)]
   ["Maven, a first module that did not compile" "[INFO] BUILD FAILURE\n"]
   ["Cargo crashed in one workspace while another ran its tests"
    (str "a:test: running 7 tests\nb:test: " cargo-crash "a:test: " cargo-run)]
   ["pytest stopped in a workspace" "=== 2 passed in 0.01s ===\napi:test: !! Interrupted: 1 error !!\n"]
   ["go test, broken build in a workspace" "=== 2 passed in 0.01s ===\napi:test: FAIL\ta/b [build failed]\n"]
   ["Maven failed in a workspace" "=== 2 passed in 0.01s ===\napi:test: [INFO] BUILD FAILURE\n"]
   ["Cargo, doc tests that did not build" (str cargo-run "error: doctest failed, to rerun pass `--doc`\n")]
   ["Cargo crashed, then clojure.test passed" (str cargo-run clojure-run cargo-crash)]
   ["Cargo crashed, then clojure.test passed, with joined streams"
    (str cargo-run "running 1 test\n" cargo-crash clojure-run)]
   ["Cargo crashed, then its next binary passed, with joined streams"
    (str "running 1 test\n" cargo-crash "running 7 tests\n" cargo-run)]])

(deftest ^{:stratum 1} test-a-failing-run-fails-with-its-counts
  (doseq [[runner output exit-code failures errors] failing-runs
          exit [exit-code 0]]
    (testing (str "given a failing " runner " run that exited " exit " → verify and its gate fail")
      (let [parsed (verify/parse-test-output output exit)]
        (is (false? (:passed? parsed)))
        (is (= [failures errors] ((juxt :fail-count :error-count) parsed)))
        (is (not (:uncounted-error? parsed)))
        (is (not (tests-pass? (entered output exit))))))))

(deftest ^{:stratum 1} test-a-run-without-tests-does-not-pass
  (doseq [[given output] untested-runs]
    (testing (str "given " given " → no test is counted and the gate fails")
      (is (= 0 (:test-count (verify/parse-test-output output 0))))
      (is (not (tests-pass? (entered output 0)))))))

(deftest ^{:stratum 1} test-unreadable-output-does-not-pass
  (doseq [[given output] unreadable-runs]
    (testing (str "given " given " and exit 0 → verify fails and says it could not count tests")
      (let [ctx (entered output 0)]
        (is (true? (:parse-error? (verify/parse-test-output output 0))))
        (is (str/starts-with? (get-in ctx [:phase :result :summary])
                              (messages/t :verify/output-unparseable)))
        (is (not (tests-pass? ctx)))))))

(deftest ^{:stratum 1} test-go-without-v-counts-packages
  (doseq [[given output message-key counts]
          [["go test without -v"
            "ok  \tacme/pay\t0.012s\nok  \tacme/web\t(cached)\tcoverage: 80.0% of statements\n?   \tacme/cli\t[no test files]\n"
            :verify/packages-passed {:package-count 2}]
           ["go test -v with every test skipped, then go test"
            "--- SKIP: TestC (0.00s)\nPASS\nok  \tacme/pay\t0.012s\nok  \tacme/web\t0.010s\n"
            :verify/packages-passed {:package-count 1}]
           ["go test in a workspace, then no changed brick" "api:test: ok  \tacme/pay\t0.012s\nNo changed bricks\n"
            :verify/packages-passed {:package-count 1}]
           ["go test, then pytest" "ok  \tacme/pay\t0.012s\n=== 2 passed in 0.01s ===\n"
            :verify/tests-and-packages-passed {:pass-count 2 :package-count 1}]]]
    (testing (str "given " given " → a package whose tests are not counted is counted, and named as one")
      (let [ctx (entered output 0)]
        (is (= (merge {:pass-count 0} counts)
               (select-keys (get-in ctx [:phase :result :metrics]) [:pass-count :package-count])))
        (is (= (messages/t message-key counts) (get-in ctx [:phase :result :summary])))
        (is (tests-pass? ctx))))))

(deftest ^{:stratum 1} test-printed-text-does-not-decide-a-run
  (doseq [[runner output tests] [["clojure.test" clojure-run 5] ["Cargo" cargo-run 7]]
          exit-code             [0 killed-exit]]
    (testing (str "given a clean " runner " run whose tests print another runner's summary, and exit " exit-code
                  " → its own counts and exit code")
      (let [parsed (verify/parse-test-output (str printed-failure output) exit-code)]
        (is (= (zero? exit-code) (:passed? parsed)))
        (is (= tests (:test-count parsed)))
        (is (zero? (:fail-count parsed)))
        (is (= (when-not (zero? exit-code) exit-code) (:exit-code parsed)))))))

(deftest ^{:stratum 1} test-a-compile-error-after-another-runners-summary-is-listed
  (testing "given `cargo test && bb test` whose Clojure code does not compile → the compile error"
    (let [parsed (verify/parse-test-output (str cargo-run compile-error "\n") 1)]
      (is (true? (:uncounted-error? parsed)))
      (is (= [compile-error] (:compile-errors parsed))))))

(deftest ^{:stratum 1} test-a-run-with-nothing-to-test-passes
  (doseq [[given output]
          [["every Jest test skipped, then no changed brick" "Tests:       2 skipped, 2 total\n✓ No changed bricks\n"]
           ["a runner that says so within a line, and no summary" "[info] nothing to test\n"]]]
    (testing (str "given " given " → a pass")
      (is (true? (:no-tests? (verify/parse-test-output output 0))))
      (is (tests-pass? (entered output 0))))))

(deftest ^{:stratum 1} test-printed-text-does-not-hide-a-stopped-clojure-run
  (doseq [before    ["1 passed in 0.02s\n" cargo-run]
          exit-code [killed-exit 0]]
    (testing (str "given a clojure.test run stopped after a failure, and exit " exit-code " → that failure")
      (let [output (str before clojure-failure)
            parsed (verify/parse-test-output output exit-code)]
        (is (false? (:passed? parsed)))
        (is (= output (:output parsed)))
        (is (= 1 (:fail-count parsed)))
        (is (= ["t1"] (map :test (:failures parsed))))))))

(deftest ^{:stratum 1} test-the-runner-that-failed-explains-a-failed-run
  (doseq [[given output] [["cargo test && bb test" (str cargo-run failing-clojure-run)]
                          ["bb test && pytest" (str clojure-run "=== 1 failed, 2 passed in 0.12s ===\n")]
                          ["cargo test && npm test" (str cargo-run "Tests:       1 failed, 2 passed, 3 total\n")]]]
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
