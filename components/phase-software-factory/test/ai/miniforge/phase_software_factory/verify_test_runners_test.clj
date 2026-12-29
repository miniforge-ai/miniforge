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

(def ^{:stratum 0} ^:private cargo-run
  "test result: ok. 7 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 0.00s\n")

(def ^{:stratum 0} ^:private empty-cargo-run
  "test result: ok. 0 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n")

(def ^{:stratum 0} ^:private clojure-failure
  "What clojure.test prints for a failed test, before its summary."
  "FAIL in (t1) (a_test.clj:3)\nexpected: 1\n")

(def ^{:stratum 0} ^:private failed-clojure-run
  "One test with two failed assertions."
  "Ran 1 tests containing 2 assertions.\n2 failures, 0 errors.\n")

(def ^{:stratum 0} ^:private cargo-crash
  "What Cargo prints to stderr, which verify reads last, when a binary crashes."
  "error: test failed, to rerun pass `--test crash`\n")

(def ^{:stratum 0} ^:private compile-error
  "Syntax error compiling at (a/b.clj:3:1).")

(def ^{:stratum 0} ^:private printed-failure
  "A line that a test printed, not a runner."
  "1 failed in 0.02s\n")

(def ^{:stratum 0} ^:private killed-exit
  "The exit code a shell reports for a process SIGKILL ended."
  137)

(def ^{:stratum 0} ^:private untested-runs
  "[case output] for runs that exited 0 without running a test."
  [["pytest skipped every test" "============================== 1 skipped in 0.01s =====\n"]
   ["pytest expected every test to fail, so may have run none" "=== 1 xfailed in 0.01s ===\n"]
   ["pytest skipped tests whose reasons, and a test's print, quote other runners"
    (str "1 passed in 0.01s on the previous attempt\nok  \tsetup complete\n--- PASS: the thing\n"
         "test result: ok. 7 passed; 0 failed on the previous attempt\n[\"nothing to test\"]\n"
         "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors. before\nRan 5 tests containing 10 assertions. before\n0 failures, 0 errors.\n"
         "Expected: 2 passed in 0.01s\n[info]: 2 passed in 0.01s\n[INFO]: 2 passed in 0.01s\n"
         "unit test: 2 passed in 0.01s\nFAIL\tx --- PASS: y\n"
         "SKIPPED [1] a.py:3: Tests: 2 passed, 2 total\nSKIPPED [1] a.py:4:       Tests  2 passed (2)\n"
         "SKIPPED [1] a.py:5: Tests run: 2, Failures: 0, Errors: 0, Skipped: 0\n"
         "SKIPPED [1] a.py:6: test result: ok. 2 passed; 0 failed\n4 skipped in 0.01s\n")]
   ["Jest skipped every test, beside a workspace with nothing to test" "docs:test: nothing to test\nTests:       2 skipped, 2 total\n"]
   ["go test -v skipped every test" "--- SKIP: TestC (0.00s)\nPASS\nok  \tacme/pay\t0.012s\n"]
   ["go test -v skipped every test in two workspaces at once" (str "docs:test: nothing to test\na:test: --- SKIP: TestA (0.00s)\nb:test: --- SKIP: TestB (0.00s)\n"
                                                                   "a:test: ok  \tacme/a\t0.01s\nb:test: ok  \tacme/b\t0.01s\n")]
   ["go test matched no test" "ok  \tacme/pay\t0.012s [no tests to run]\n"]
   ["go test in one directory matched no test" "setup testing: warning: no tests to run\nPASS\nok  \tacme/pay\t0.012s\n"]
   ["go test -fuzz matched no target, in one directory and in a list" "testing: warning: no fuzz tests to fuzz\nPASS\nok  \ta/b\t0.01s\nok  \ta/c\t0.01s [no fuzz tests to fuzz]\n"]
   ["go test -v ran no subtest, in one directory" "--- PASS: TestA (0.00s)\n--- SKIP: TestB (0.00s)\n--- PASS: TestC (0.00s)\ntesting: warning: no tests to run\nPASS\nok  \ta/b\t0.01s\n"]
   ["go test found no test files" "?   \tacme/pay\t[no test files]\n"]
   ["Cargo and clojure.test found no test, then no changed brick" "test result: ok. 0 passed; 0 failed\nRan 0 tests containing 0 assertions.\n0 failures, 0 errors.\nNo changed bricks\n"]
   ["Maven skipped every test" "[WARNING] Tests run: 2, Failures: 0, Errors: 0, Skipped: 2\n"]])

(def ^{:stratum 0} ^:private unreadable-runs
  "[case output] that no runner's summary matches."
  [["prose about tests, in color" "\u001b[1mAll 12 tests passed\u001b[0m, 3 packages in 0.5s\n"]
   ["a line shaped like pytest's" "3 packages in 0.50s\n"]
   ["no changed brick, but one workspace that says nothing" "No changed bricks\na:test: No changed bricks\nb:test: 3 links\n"]
   ["pytest -qq and its skip reason" "SKIPPED [1] test_a.py:3: nothing to test\n"]
   ["a Maven class line without the totals" "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.05 s -- in acme.ATest\n"]])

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

(def ^{:stratum 1} ^:private failing-runs
  "[runner output exit-code passed failures errors] for runs with a failing test."
  [["pytest"
    (str "FAILED test_fail.py::test_x - assert 1 == 2\nERROR test_fail.py::test_y - RuntimeError: boom\n"
         "==================== 1 failed, 1 xfailed, 1 error in 0.02s =====================\n")
    1 0 1 1]
   ["pytest, a setup and a skipped test's teardown that failed, then a setup and a passing test's teardown"
    "_ ERROR at setup of a _\n_ ERROR at teardown of b _\n1 skipped, 2 errors in 0.04s\n_ ERROR at setup of c _\n_ ERROR at teardown of d _\n2 passed, 2 errors in 0.01s\n" 1 1 0 4]
   ["pytest, a skipped test's teardown" "___ ERROR at teardown of test_a ___\n=== 1 skipped, 1 error in 0.04s ===\nNo changed bricks\n" 1 0 0 1]
   ["pytest, broken import" "!!!! Interrupted: 1 error during collection !!!!\n=== 1 error in 0.05s ===\n" 2 0 0 1]
   ["Jest" "Test Suites: 1 failed, 1 passed, 2 total\nTests:       1 failed, 2 passed, 3 total\n" 1 2 1 0]
   ["Vitest" " Test Files  1 failed (1)\n      Tests  2 failed | 1 passed (3)\n" 1 1 2 0]
   ["go test -v, after a package that ran no subtest" "--- PASS: TestB (0.00s)\n--- SKIP: TestC (0.00s)\ntesting: warning: no tests to run\nPASS\nok  \ta/b\t0.01s [no tests to run]\n--- FAIL: TestA (0.00s)\n    a_test.go:7: boom\nFAIL\nFAIL\ta/pay\t0.012s\nok  \ta/web\t0.010s\nFAIL\n" 1 0 1 0]
   ["Jest in two workspaces" "a:test: Tests:       1 failed, 1 total\nb:test: Tests:       2 failed, 1 passed, 3 total\n" 1 1 3 0]
   ["Cargo in a workspace, before clojure.test" (str "a:test: test result: FAILED. 1 passed; 1 failed\n" clojure-run) 1 6 1 0]
   ["clojure.test, two namespaces, one with a split summary" (str failed-clojure-run (str/replace clojure-run "\n0" "\nlog\n1")) 1 4 3 0]
   ["clojure.test, two summaries at once, then a log line after a count" (str "Ran 2 tests containing 2 assertions.\n" clojure-run "1 failures, 1 errors.\nRan 1 tests containing 1 assertions.\n1 failures, 0 errors.INFO up\n") 0 5 2 1]
   ["Jest in a workspace, inside clojure.test's summary" (str/replace clojure-run "\n0" "\na:test: Tests:       1 failed, 1 total\n0") 1 5 1 0]
   ["clojure.test, Cargo's form, then a Cargo test that prints a failure" (str failed-clojure-run "test result: ok. 7 passed; 0 failed\nrunning 1 test\n1 failed in 0.02s\ntest result: FAILED. 0 passed; 1 failed\n") 1 7 3 0]
   ["Maven" "[ERROR] Tests run: 3, Failures: 1, Errors: 1, Skipped: 0\n[INFO] BUILD FAILURE\n" 1 1 1 1]])

(def ^{:stratum 1} ^:private passing-runs
  "[runner output tests-counted] for runs that exited 0."
  [["pytest" "test_pass.py ..s    [100%]\n\n=========== 2 passed, 1 skipped in 0.01s ===========\n" 2]
   ["pytest -q" "..s                              [100%]\n2 passed, 1 skipped in 0.00s\n" 2]
   ["pytest --color=yes"
    (str "\u001b[32m========================= \u001b[32m\u001b[1m2 passed\u001b[0m, "
         "\u001b[33m1 skipped\u001b[0m\u001b[32m in 0.02s\u001b[0m\u001b[32m =========\u001b[0m\n")
    2]
   ["pytest, over a minute" "=== 40 passed, 3 warnings in 90061.21s (1 day, 1:01:01) ===\n" 40]
   ["pytest, expected failures" "=== 1 passed, 1 xfailed, 1 xpassed in 0.02s ===\n" 2]
   ["pytest 4" "=== 3 passed in 0.12 seconds ===\n" 3]
   ["pytest whose test prints banners" "!!! setup complete !!!\n_ ERROR at teardown of x _\n=== 2 passed in 0.01s ===\n" 2]
   ["Jest" "Test Suites: 1 passed, 1 total\nTests:       1 skipped, 2 todo, 5 passed, 8 total\nSnapshots:   0 total\n" 5]
   ["clojure.test, then six workspaces"
    (str clojure-run "docs:test: 3 links\nweb:test: Tests:       3 passed, 3 total\npackages/api test: Tests:       4 passed, 4 total\n"
         "[@acme/ui]: Tests:       1 passed, 1 total\n\u001b[36mapi:test:unit: \u001b[0m=== 2 passed in 0.01s ===\n"
         "clj:test: Ran 5 tests containing 10 assertions.\nclj:test: log\nclj:test: 0 failures, 0 errors.\n"
         "pay:test: [INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0\n")
    25]
   ["pytest whose tests quote other runners' failures"
    (str "saw Test Suites: 1 failed, 1 total\nTest Suites: 1 failed\nsaw  Test Files  1 failed (1)\n"
         "saw [INFO] BUILD FAILURE\n--- FAIL: the thing\nFAIL\ta/b\t3 of --- FAIL: 4\n=== 2 passed in 0.01s ===\n")
    2]
   ["Vitest" " Test Files  1 passed (1)\n      Tests  3 passed | 1 expected fail | 1 skipped (5)\n" 4]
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
   ["Cargo in color" (str "running 7 tests\n" printed-failure failed-clojure-run "test result: \u001b[32mok\u001b[0m. 7 passed; 0 failed; 0 ignored\n") 7]
   ["Cargo, clojure.test, a count in Cargo's form, pytest, then Cargo with no tests"
    (str "running 7 tests\n" failed-clojure-run cargo-run clojure-run "test result: ok. 1 passed; 0 failed\n1 passed in 0.01s\n" empty-cargo-run) 14]
   ["clojure.test, then pytest" (str clojure-run (str/replace clojure-run "." ". before") "=== 2 passed in 0.01s ===\n" (str/replace clojure-run #"5|10" "0")) 7]
   ["clojure.test with a split summary, whose test prints failures" (str "=== 1 failed in 0.02s ===\n" clojure-failure (str/replace clojure-run "\n0" (str (str/join (repeat 100 "\n\tat a.b")) "\n0"))) 5]
   ["clojure.test whose test prints Cargo's error, then three summaries at once" (str cargo-crash printed-failure "Ran 2 tests containing 2 assertions.\nRan 0 tests containing 0 assertions.\n" (str/replace clojure-run #"5|10" "0") "0 failures, 0 errors.\n0 failures, 0 errors.\n") 2]
   ["Cargo whose tests print other failures" (str "running 7 tests\n" cargo-crash failed-clojure-run "now running 1 test\n" cargo-run) 7]
   ["clojure.test whose test prints a workspace's failure" (str "a:test: " printed-failure "b:test: " clojure-failure clojure-run) 5]
   ["pytest whose test prints many prefixes" (str (str/join (repeat 50000 "a:test: ")) "\n=== 2 passed in 0.01s ===\n") 2]
   ["Cargo with no tests, then pytest" (str empty-cargo-run "=== 10 passed in 0.10s ===\n") 10]
   ["pytest, then Cargo with no tests" (str "=== 10 passed in 0.10s ===\n" empty-cargo-run) 10]
   ["Cargo whose test prints a clojure.test failure" (str clojure-failure cargo-run) 7]
   ["a workspace with nothing to test, pytest, then Jest" "docs:test: nothing to test\n=== 2 passed in 0.01s ===\nTests:       5 passed, 5 total\n" 7]
   ["pytest, then a linter" "=== 2 passed in 0.01s ===\n0 failures, 0 errors.\nTotal Errors 1 error, fixed\n" 2]])

(def ^{:stratum 1} ^:private broken-runs
  "[case output] for runs that failed with no test counted as failed."
  [["pytest, a plugin that crashed" "INTERNALERROR> RuntimeError: boom\n\n=== 2 passed in 0.02s ===\n"]
   ["pytest, stopped by a test" "!!!! _pytest.outcomes.Exit: db is down !!!!\n=== 1 passed in 0.02s ===\n"]
   ["pytest, stopped from the keyboard" "!!!! KeyboardInterrupt !!!!\n=== 1 passed in 0.02s ===\n"]
   ["Cargo passed, then a Jest suite did not load"
    (str cargo-run "Test Suites: 1 failed, 1 total\nTests:       0 total\ntest result: ok. 7 passed; 0 failed before\n"
         "see " cargo-run "0 failures, 0 errors.\n" (str/replace clojure-run "errors." "errors. before"))]
   ["go test, broken build" "ok  \tacme/web\t0.010s\nFAIL\tacme/pay [build failed]\nFAIL\n"]
   ["Jest, a suite that did not load" "Test Suites: 1 failed, 1 passed, 2 total\nTests:       2 passed, 2 total\n"]
   ["Vitest, a file that did not load" " Test Files  1 failed | 1 passed (2)\n      Tests  2 passed (2)\n"]
   ["Vitest, an unhandled error" " Test Files  1 passed (1)\n      Tests  2 passed (2)\n     Errors  1 error\n"]
   ["Maven, a later module that did not compile" "[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0\n[INFO] BUILD FAILURE\n"]
   ["Cargo, a test binary that crashed" (str cargo-run "running 1 test\n" cargo-crash)]
   ["Cargo crashed before any summary, then pytest passed" (str "running 1 test\n=== 2 passed in 0.01s ===\n" cargo-crash)]
   ["Maven, a first module that did not compile" "[INFO] BUILD FAILURE\n"]
   ["Cargo crashed in one workspace while another ran its tests" (str "a:test: running 7 tests\nb:test: " cargo-crash "a:test: " cargo-run)]
   ["pytest stopped, behind two prefixes" "=== 2 passed in 0.01s ===\napi:test: a/b test: !! Interrupted: 1 error !!\n"]
   ["Cargo, doc tests that did not build" (str cargo-run "error: doctest failed, to rerun pass `--doc`\n")]
   ["Cargo crashed, then clojure.test passed" (str cargo-run clojure-run cargo-crash)]
   ["Cargo crashed, then clojure.test passed, with joined streams"
    (str cargo-run "running 1 test\n" cargo-crash "test result: ok. 7 passed; 0 failed before\n" clojure-run)]
   ["Cargo crashed, then its next binary passed, with joined streams"
    (str "running 1 test\n" cargo-crash "running 7 tests\n" cargo-run)]])

(deftest ^{:stratum 1} test-a-run-without-tests-does-not-pass
  (doseq [[given output] untested-runs]
    (testing (str "given " given " → no test is counted and the gate fails")
      (is (= [false 0] ((juxt :passed? :test-count) (verify/parse-test-output output 0))))
      (is (not (tests-pass? (entered output 0)))))))

(deftest ^{:stratum 1} test-unreadable-output-does-not-pass
  (doseq [[given output] unreadable-runs]
    (testing (str "given " given " and exit 0 → verify fails and says it counted no test")
      (let [ctx (entered output 0)]
        (is (= [true output] ((juxt :parse-error? :output) (verify/parse-test-output output 0))))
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
           ["a workspace's Go warning, go test, then pytest" "a:test: testing: warning: no tests to run\nok  \tacme/pay\t0.012s\n=== 2 passed in 0.01s ===\n"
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
  (doseq [[given before] [["cargo test" cargo-run] ["a workspace's Jest run" "web:test: Tests:       3 passed, 3 total\n"]]]
    (testing (str "given " given ", then `bb test` whose Clojure code does not compile → the compile error")
      (let [parsed (verify/parse-test-output (str before compile-error "\n") 1)]
        (is (true? (:uncounted-error? parsed)))
        (is (= [compile-error] (:compile-errors parsed)))))))

(deftest ^{:stratum 1} test-a-run-with-nothing-to-test-passes
  (doseq [[given output]
          [["every Jest test skipped, then no changed brick" "Tests:       2 skipped, 2 total\n✓ No changed bricks\n"]
           ["two workspaces with no changed brick" "a:test: No changed bricks\nb:test: No changed bricks\n"]
           ["a runner that says so after a colored tag, and no summary" "\u001b[34m[info]\u001b[0m nothing to test\n"]]]
    (testing (str "given " given " → a pass")
      (is (true? (:no-tests? (verify/parse-test-output output 0))))
      (is (tests-pass? (entered output 0))))))

(deftest ^{:stratum 1} test-printed-text-does-not-hide-a-stopped-clojure-run
  (doseq [[before exit-code] [["1 passed in 0.02s\n" killed-exit] ["1 passed in 0.02s\n" 0]
                              [cargo-run killed-exit] [cargo-run 0] [clojure-run killed-exit] [clojure-run 0]
                              [(str "running 7 tests\n" clojure-run cargo-run) 0]]]
    (testing (str "given a clojure.test run stopped after a failure, and exit " exit-code " → that failure")
      (let [output (str before clojure-failure (str/replace clojure-run "." ". before"))
            parsed (verify/parse-test-output output exit-code)]
        (is (false? (:passed? parsed)))
        (is (= output (:output parsed)))
        (is (= 1 (:fail-count parsed)))
        (is (= (:test-count parsed) (:pass-count parsed)) "the unfinished run counted no test")
        (is (= ["t1"] (map :test (:failures parsed))))))))

(deftest ^{:stratum 1} test-the-runner-that-failed-explains-a-failed-run
  (doseq [[given output] [["cargo test && bb test" (str cargo-run clojure-failure (str/replace clojure-run "0 failures" "1 failures"))]
                          ["bb test && pytest" (str clojure-run "=== 1 failed, 2 passed in 0.12s ===\n")]
                          ["cargo test && npm test" (str cargo-run "Tests:       1 failed, 2 passed, 3 total\n")]]]
    (testing (str "given " given " with a test failing in the second → that failure is counted")
      (let [parsed (verify/parse-test-output output 1)]
        (is (= 1 (:fail-count parsed)))
        (is (= (dec (:test-count parsed)) (get-in (entered output 1) [:phase :result :metrics :pass-count])))
        (is (not (:uncounted-error? parsed))))))
  (let [output (str (str/join (repeat 15 clojure-failure)) failed-clojure-run "test result: FAILED. 0 passed; 1 failed\n" (str/join (repeat 15 "web:test: FAIL in (t2) (b_test.clj:3)\n")))]
    (is (= {"t1" 15 "t2" 5} (frequencies (map :test (:failures (verify/parse-test-output output 1))))) "every result names its tests, up to the cap")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-failing-run-fails-with-its-counts
  (doseq [[runner output exit-code passed failures errors] failing-runs
          exit [exit-code 0]]
    (testing (str "given a failing " runner " run that exited " exit " → verify and its gate fail")
      (let [parsed (verify/parse-test-output output exit)]
        (is (false? (:passed? parsed)))
        (is (= [passed failures errors] ((juxt :pass-count :fail-count :error-count) parsed)))
        (is (not (:uncounted-error? parsed)))
        (is (not (tests-pass? (entered output exit))))))))

(deftest ^{:stratum 2} test-a-passing-run-passes-with-its-count
  (doseq [[runner output tests] passing-runs]
    (testing (str "given a passing " runner " run → verify and its gate pass with the tests counted")
      (let [parsed (verify/parse-test-output output 0)
            ctx    (entered output 0)]
        (is (= [true nil] ((juxt :passed? :no-tests?) parsed)))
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

(comment ::verify-test-runners)
