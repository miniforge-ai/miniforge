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
(ns ai.miniforge.phase-software-factory.verify-failure-modes-test
  "Tests for verify phase failure modes.

   Covers: environment-based test execution, fail-fast on missing env-id,
   test runner errors, and leave-verify redirect suppression."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [clojure.string :as str]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.phase-software-factory.gap-wiring :as gap-wiring]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.verify.output-config :as output-config]
   [ai.miniforge.phase-software-factory.verify :as verify]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} phase-test-config-resource
  "config/phase/test-support-namespaces.edn")

;------------------------------------------------------------------------------ Test Fixtures
(def ^{:stratum 0} ^:private run-tests-var
  #'verify/run-tests!)

(defn ^{:stratum 0} create-base-context
  "Base context with executor environment."
  []
  {:execution/id (random-uuid)
   :execution/environment-id (random-uuid)
   :execution/worktree-path "/tmp/test-worktree"
   :execution/input {:description "Test task" :title "Test" :intent "testing"}
   :execution/metrics {:tokens 0 :duration-ms 0}
   :execution/phase-results {}})

(deftest ^{:stratum 0} parse-test-output-marks-unparseable-output-test
  (testing "the real parser treats unparseable output as one actionable error"
    (let [result (verify/parse-test-output "Syntax error compiling at src/example.clj:12:3"
                                           1)]
      (is (false? (:passed? result)))
      (is (true? (:parse-error? result)))
      (is (= 1 (:error-count result)))
      (is (= 0 (:fail-count result))))))

(def ^{:stratum 0} ^:private cargo-workspace-output
  "`cargo test --workspace` output: a library with no unit tests, then an
   integration-test binary and doc tests."
  (str "     Running unittests src/lib.rs\n"
       "test result: ok. 0 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n"
       "     Running tests/api.rs\n"
       "test result: ok. 7 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n"
       "   Doc-tests mylib\n"
       "test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out\n"))

(deftest ^{:stratum 0} parse-test-output-exit-code-is-authoritative-test
  ;; A change-scoped runner can print a clean "Ran N ... 0 failures, 0 errors"
  ;; line from in-scope bricks while another brick fails to COMPILE and the
  ;; runner exits non-zero. The parser must not report success on the text
  ;; alone — exit code is authoritative.
  (let [clean-text "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors."]
    (testing "clean counts + zero exit -> pass"
      (is (true? (:passed? (verify/parse-test-output clean-text 0)))))
    (testing "clean counts + non-zero exit -> fail, reflected as an error"
      (let [r (verify/parse-test-output clean-text 1)]
        (is (false? (:passed? r)))
        (is (pos? (:error-count r)) "a non-zero exit must surface as at least one error")))
    (testing "'nothing to test' + zero exit -> pass (legitimately no tests)"
      (let [r (verify/parse-test-output "No changed bricks to test" 0)]
        (is (true? (:passed? r)))
        (is (true? (:no-tests? r)))))
    (testing "given bb test's no-project message + zero exit → passes as nothing to test"
      (let [r (verify/parse-test-output "✓ No changed or affected projects since stable" 0)]
        (is (true? (:passed? r)))
        (is (true? (:no-tests? r)))))
    (testing "given a no-project message, then another command's summary → the summary's counts"
      (let [r (verify/parse-test-output
               (str "✓ No changed or affected projects since stable\n" clean-text) 0)]
        (is (true? (:passed? r)))
        (is (= 5 (:test-count r)))
        (is (not (:no-tests? r)))))
    (testing "'nothing to test' + non-zero exit -> fail, reflected as an error (not '0 errors')"
      (let [r (verify/parse-test-output "nothing to test" 1)]
        (is (false? (:passed? r)))
        (is (= 1 (:error-count r)) "a failed run must not report 0 errors")))))

;------------------------------------------------------------------------------ Leave-verify redirect suppression tests (PR #288)
(defn ^{:stratum 0} make-leave-ctx
  "Build a minimal context suitable for leave-verify."
  [result on-fail]
  (cond-> {:phase {:started-at (- (System/currentTimeMillis) 1000)
                   :result result
                   :iterations 1}
           :execution {:phases-completed []}
           :execution/metrics {:tokens 0 :duration-ms 0}}
    on-fail (assoc :phase-config {:on-fail on-fail})))

(def ^{:stratum 0} ^:private multi-namespace-run
  "Two namespaces the way the Polylith runner prints them: the first clean,
   the second with one failure, then the runner's colored project roll-up
   that repeats the same numbers."
  (str "Testing ai.miniforge.anomaly.interface.timestamp-test\n\n"
       "Ran 3 tests containing 4 assertions.\n0 failures, 0 errors.\n\n"
       "Testing ai.miniforge.phase-software-factory.gap-wiring-test\n\n"
       "FAIL in (recording-is-a-no-op-without-a-configured-codex) (gap_wiring_test.clj:106)\n"
       "no codex configured -> no gap to measure -> nothing written\n"
       "expected: (= {:entries [], :skipped 0} (gap/read-ledger dir))\n"
       "  actual: (not (= {:entries [], :skipped 0} {:entries [], :torn-lines 0}))\n\n"
       "Ran 7 tests containing 16 assertions.\n1 failures, 0 errors.\n\n"
       "\u001b[31mTest results: 15 passes, 1 failures, 0 errors.\u001b[0m\n"))

(def ^{:stratum 0} ^:private untested-bricks-report
  "What `bb test` prints before exiting 1 when no project runs a brick's
   tests: `scripts/test-since-stable.bb` prints
   `bb-test-runner/untested-bricks-report` with `println`; this is its text."
  (str "No project under projects/ runs the tests of these bricks:\n"
       "  components/trace-context\n"
       "Add each to the :deps of a project that should test it, and remove it "
       "from that project's :test :exclude in workspace.edn if it is listed "
       "there. Its deps.edn must also list \"test\" under :aliases :test "
       ":extra-paths, where Polylith finds its tests.\n"))

(def ^{:stratum 0} ^:private clean-counts
  "Per-namespace counts with nothing failing: all a run prints when it is
   killed after its last finished namespace."
  "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors.\n")

(def ^{:stratum 0} ^:private cut-after-failure
  "A run stopped after a namespace's FAIL block, before that namespace's
   summary line: every summed count is clean, but a test failed."
  (str "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors.\n\n"
       "Testing demo.cut-test\n\n"
       "FAIL in (cut-off-test) (cut_test.clj:7)\n"
       "expected: 1\n  actual: 2\n"))

(def ^{:stratum 0} ^:private cut-in-first-namespace
  "A run stopped inside its first namespace, after a FAIL block and before
   any summary line."
  (str "Testing demo.first-test\n\n"
       "FAIL in (first-test) (first_test.clj:4)\n"
       "expected: 1\n  actual: 2\n"))

(def ^{:stratum 0} ^:private cut-after-many-blocks
  "A run stopped after one more FAIL block than verify keeps, then an ERROR
   block, before that namespace's summary line."
  (str "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors.\n\n"
       (str/join (repeat (inc output-config/max-failure-blocks)
                         "FAIL in (many-test) (many_test.clj:3)\nexpected: 1\n  actual: 2\n\n"))
       "ERROR in (boom-test) (many_test.clj:9)\njava.lang.Exception: boom\n"))

(def ^{:stratum 0} ^:private passing-run-printing-a-header
  "A passing run whose test printed a failure header of its own, as a test
   of a test runner can when it logs its fixture: no test of this run failed."
  (str "Testing demo.runner-test\n"
       "FAIL in (fixture-test) (fixture.clj:1)\n\n"
       "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors.\n"))

(def ^{:stratum 0} ^:private sigkill
  "SIGKILL's signal number, the one the kernel's out-of-memory killer sends."
  9)

(def ^{:stratum 0} ^:private rate-limit-test-failed
  "A run whose one failing test is named for rate limits. Verify's summary
   names that test."
  (str "Testing demo.client-test\n\n"
       "FAIL in (rate-limit-retry-test) (client_test.clj:9)\n"
       "expected: 1\n  actual: 2\n\n"
       "Ran 1 tests containing 1 assertions.\n1 failures, 0 errors.\n"))

(def ^{:stratum 0} ^:private failed-429-times
  "A run that counts 429 failures. Verify's summary states the count."
  "Ran 429 tests containing 429 assertions.\n429 failures, 0 errors.\n")

(def ^{:stratum 0} ^:private oom-killed-exit
  "The exit code of a run SIGKILL stopped: `output-config/signal-exit-base`
   plus `sigkill`."
  137)

(def ^{:stratum 0} ^:private highest-exit-code
  "The highest exit code. Less the signal base it is 127, past the last
   signal number, so it names no signal."
  255)

(defn- ^{:stratum 0} poly-compile-error
  "The line `poly test` prints for a test namespace that did not compile at
   `location`: the statement it could not run, then its exception: the
   message, the compiler's error and its `cause`, and the exception's data,
   the statement again."
  [location cause]
  (str "\u001b[31mCouldn't run test statement\u001b[0m for the miniforge project: "
       "(do (clojure.core/require (quote demo.broken-test))) \u001b[31m"
       "clojure.lang.ExceptionInfo: Error while evaluating form "
       "(do (clojure.core/require (quote demo.broken-test))) in class-loader. "
       "Cause: java.lang.reflect.InvocationTargetException; "
       "Syntax error compiling at (" location ").; " cause
       " {:form (do (clojure.core/require (quote demo.broken-test)))}\u001b[0m\n"))

(def ^{:stratum 0} ^:private unresolved-thrown
  "The compiler's cause for `thrown?` used outside an `is` form."
  "java.lang.RuntimeException: Unable to resolve symbol: thrown? in this context")

(def ^{:stratum 0} ^:private compile-error-stack-trace
  "The same error as a stack trace prints it: the location, no cause."
  (str "clojure.lang.Compiler$CompilerException: "
       "Syntax error compiling at (demo/broken_test.clj:196:14).\n"
       "\tat clojure.lang.Compiler.analyze(Compiler.java:7340)\n"))

(def ^{:stratum 0} ^:private poly-compile-error-cause
  "What the implementer needs from poly's line for `unresolved-thrown`: file,
   line and cause."
  (str "Syntax error compiling at (demo/broken_test.clj:196:14). "
       "java.lang.RuntimeException: Unable to resolve symbol: thrown? in this context"))

(defn- ^{:stratum 0} poly-missing-component-error [project interface]
  (str "\u001b[31m  Error 107: \u001b[0mMissing components in the \u001b[35m" project
       "\u001b[0m project for these interfaces: \u001b[33m" interface "\u001b[0m\n"))

(def ^{:stratum 0} ^:private poly-unnecessary-component-warning
  "A warning `poly test` prints in color. Warnings stop no test."
  "\u001b[33m  Warning 207: \u001b[0mUnnecessary components were found in the core project\n")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} poly-workspace-errors
  "What `poly test` prints when it refuses to run any test because the `core`
   and `tui` projects lack the component for `interface`: an error for each,
   with a warning between."
  [interface]
  (str (poly-missing-component-error "core" interface)
       poly-unnecessary-component-warning
       (poly-missing-component-error "tui" interface)))

(def ^{:stratum 1} ^:private uncompiled-namespace-run
  "A poly run with one clean namespace and one that did not compile. Poly
   prints the error twice, plus a stack trace of it, and counts it only in
   its roll-up line, which the per-namespace summary pattern skips, so no
   test is counted as failed."
  (str clean-counts
       compile-error-stack-trace
       (poly-compile-error "demo/broken_test.clj:196:14" unresolved-thrown)
       "\u001b[31mTest results: 0 passes, 0 failures, 1 errors.\u001b[0m\n"
       (poly-compile-error "demo/broken_test.clj:196:14" unresolved-thrown)))

(def ^{:stratum 1} ^:private killed-after-printed-header
  "A run stopped in its next namespace after a namespace that printed a
   failure header and then reported no failure."
  (str passing-run-printing-a-header "\nTesting demo.next-test\n"))

(deftest ^{:stratum 1} parse-test-output-sums-every-cargo-summary-test
  (testing "every Cargo test binary's summary counts, not just the first, so a
            library without unit tests does not hide the integration tests"
    (let [result (verify/parse-test-output cargo-workspace-output 0)]
      (is (true? (:passed? result)))
      (is (= 9 (:test-count result)))
      (is (= 0 (:fail-count result)))))
  (testing "a failure in a later binary is counted"
    (let [output (str cargo-workspace-output
                      "test result: FAILED. 3 passed; 1 failed; 0 ignored; 0 measured; 0 filtered out\n")
          result (verify/parse-test-output output 101)]
      (is (false? (:passed? result)))
      (is (= 13 (:test-count result)))
      (is (= 1 (:fail-count result))))))

(defn ^{:stratum 1} with-passing-tests [body-fn]
  (with-redefs-fn
    {run-tests-var (fn [_ & _opts] {:passed? true :test-count 5 :pass-count 5 :assertion-count 10
                                    :fail-count 0 :error-count 0
                                    :output "Ran 5 tests containing 10 assertions.\n0 failures, 0 errors."})}
    body-fn))

(defn ^{:stratum 1} with-failing-tests [body-fn]
  (with-redefs-fn
    {run-tests-var (fn [_ & _opts] {:passed? false :test-count 3 :assertion-count 6
                                    :fail-count 2 :error-count 1
                                    :output "Ran 3 tests.\n2 failures, 1 error."})}
    body-fn))

(deftest ^{:stratum 1} verify-with-missing-environment-id-test
  (testing "verify phase fails fast when no execution environment-id is in context"
    (let [ctx (-> (create-base-context)
                  (dissoc :execution/environment-id)
                  (assoc :phase-config {:phase :verify}))
          interceptor (phase/get-phase-interceptor {:phase :verify})]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo
                            #"Verify phase has no execution environment"
                            ((:enter interceptor) ctx))
          "Verify should throw when no execution environment is available"))))

(deftest ^{:stratum 1} verify-handles-test-runner-error-gracefully-test
  (testing "verify phase handles test runner exception as test failure"
    (with-redefs-fn
      {run-tests-var (fn [_ & _opts] {:passed? false :test-count 0 :fail-count 0 :error-count 1
                                      :output "bb: command not found"})}
      (fn []
        (let [ctx (-> (create-base-context)
                      (assoc :phase-config {:phase :verify}))
              interceptor (phase/get-phase-interceptor {:phase :verify})
              result ((:enter interceptor) ctx)]
          (is (= :error (get-in result [:phase :result :status]))
              "Runner error should produce :error result")
          (is (some? (get-in result [:phase :result :metrics :test-output]))
              "Test output captured in metrics even on runner error"))))))

(deftest ^{:stratum 1} verify-preserves-unparseable-test-output-test
  (testing "unparseable test output is surfaced as actionable verify feedback"
    (with-redefs-fn
      {run-tests-var (fn [_ & _opts] {:passed? false
                                      :test-count 0
                                      :assertion-count 0
                                      :fail-count 0
                                      :error-count 1
                                      :parse-error? true
                                      :output "Syntax error compiling at src/example.clj:12:3"})}
      (fn []
        (let [ctx (-> (create-base-context)
                      (assoc :phase-config {:phase :verify}))
              interceptor (phase/get-phase-interceptor {:phase :verify})
              result ((:enter interceptor) ctx)
              message (get-in result [:phase :result :error :message])]
          (is (str/includes? message (messages/t :verify/output-unparseable)))
          (is (str/includes? message "Syntax error compiling")))))))

(deftest ^{:stratum 1} verify-bounds-unparseable-output-preview-test
  (testing "long unparseable output is bounded in the verify error message"
    (let [preview-limit output-config/verify-error-preview-limit
          suffix output-config/truncated-output-suffix
          output (apply str (repeat (+ preview-limit 50) "x"))]
      (with-redefs-fn
        {run-tests-var (fn [_ & _opts] {:passed? false
                                        :test-count 0
                                        :assertion-count 0
                                        :fail-count 0
                                        :error-count 1
                                        :parse-error? true
                                        :output output})}
        (fn []
          (let [ctx (-> (create-base-context)
                        (assoc :phase-config {:phase :verify}))
                interceptor (phase/get-phase-interceptor {:phase :verify})
                result ((:enter interceptor) ctx)
                message (get-in result [:phase :result :error :message])
                prefix (messages/t :verify/output-unparseable)]
            (is (str/ends-with? message suffix))
            (is (= (+ (count prefix) 1 preview-limit (count suffix))
                   (count message)))))))))

(deftest ^{:stratum 1} leave-verify-records-gap-misses-test
  (testing "leave-verify feeds the gap instrument before any result
            rewriting — verify failures were the dominant unrecorded
            signal in the first dogfood chunk (every failing run died at
            verify with an empty ledger)"
    (let [calls (atom [])]
      (with-redefs [gap-wiring/record-phase-misses!
                    (fn [ctx phase & _more]
                      (swap! calls conj [phase (get-in ctx [:phase :error :message])]))]
        (verify/leave-verify
         (make-leave-ctx {:status :error
                          :error {:message "Tests failed: 3 assertions"}}
                         :implement)))
      (is (= [[:verify "Tests failed: 3 assertions"]] @calls)
          "recorder called once, tagged :verify, AFTER attach-verify-error
           so the run-tests-error shape is visible as a terminal signal"))))

(deftest ^{:stratum 1} leave-verify-normal-failure-emits-repair-requested-verdict-test
  (testing "Phase 3: normal verify failure with :on-fail configured sets
            verdict :repair-requested on the phase result. FSM's
            guarded :phase/fail array dispatches to on-fail :implement
            from there."
    (let [ctx (make-leave-ctx {:status :error
                               :error {:message "Tests failed: 3 assertions"}}
                              :implement)
          result (verify/leave-verify ctx)]
      (is (= :repair-requested (get-in result [:phase :verdict]))
          "verdict :repair-requested drives FSM on-fail redirect")
      (is (= :repair-requested (get-in result [:phase :result :output :phase/verdict]))
          ":phase/verdict on the result is what determine-phase-event reads")
      (is (phase/failed? (get result :phase))))))

(deftest ^{:stratum 1} leave-verify-parse-error-with-provider-words-emits-repair-requested-test
  (testing "parse-error previews are actionable even when test output
            contains provider-like fragments. Verdict :repair-requested
            because the failure isn't a real timeout/rate-limit."
    (let [ctx (make-leave-ctx {:status :error
                               :error {:message (str (messages/t :verify/output-unparseable)
                                                     "\nHTTP 429 from project test output timed out")}
                               :metrics {:parse-error? true}}
                              :implement)
          result (verify/leave-verify ctx)]
      (is (= :repair-requested (get-in result [:phase :verdict])))
      (is (phase/failed? (get result :phase))))))

(deftest ^{:stratum 1} leave-verify-emits-verify-timeout-verdict-test
  (testing "Phase 3: timeout error sets verdict :verify/timeout. The
            FSM's :verdict/terminal? guard routes :phase/fail straight
            to :failed, bypassing :on-fail :implement — retrying the
            implementer wouldn't unblock a hung test process. This was
            the 2026-05-28 dogfood's biggest token sink."
    (let [ctx (make-leave-ctx {:status :error
                               :error {:message "Agent timed out after 600000ms"}}
                              :implement)
          result (verify/leave-verify ctx)]
      (is (= :verify/timeout (get-in result [:phase :verdict])))
      (is (= :verify/timeout (get-in result [:phase :result :output :phase/verdict])))
      (is (phase/failed? (get result :phase)))
      (is (true? (get-in result [:phase :error :timeout?]))
          "legacy :timeout? flag still in the error map (Phase 4 removes)"))))

(deftest ^{:stratum 1} leave-verify-emits-verify-rate-limited-verdict-test
  (testing "Phase 3: rate-limit error sets verdict :verify/rate-limited.
            FSM terminates rather than redirecting to implement —
            retrying the implementer doesn't change the provider quota."
    (let [ctx (make-leave-ctx {:status :error
                               :error {:message "429 rate limit exceeded"}}
                              :implement)
          result (verify/leave-verify ctx)]
      (is (= :verify/rate-limited (get-in result [:phase :verdict])))
      (is (phase/failed? (get result :phase)))
      (is (some? (get-in result [:phase :error :rate-limited?]))
          "legacy :rate-limited? flag still in error map until Phase 4"))

    (testing "rate-limit variant: 'you've hit your limit'"
      (let [ctx (make-leave-ctx {:status :error
                                 :error {:message "You've hit your limit · resets 7pm"}}
                                :implement)
            result (verify/leave-verify ctx)]
        (is (= :verify/rate-limited (get-in result [:phase :verdict])))))

    (testing "rate-limit variant: the weekly limit, whose reset names a date"
      (let [ctx (make-leave-ctx {:status :error
                                 :error {:message "You've hit your weekly limit · resets Dec 13, 3pm (UTC)"}}
                                :implement)
            result (verify/leave-verify ctx)]
        (is (= :verify/rate-limited (get-in result [:phase :verdict])))))))

(deftest ^{:stratum 1} leave-verify-emits-exhausted-when-no-on-fail-test
  (testing "Phase 3: failed verify without :on-fail set emits verdict
            :exhausted. FSM has no redirect target to take — the
            guarded array's third branch is absent at compile time."
    (let [ctx (make-leave-ctx {:status :error
                               :error {:message "Tests failed"}}
                              nil)
          result (verify/leave-verify ctx)]
      (is (= :exhausted (get-in result [:phase :verdict])))
      (is (phase/failed? (get result :phase))))))

(deftest ^{:stratum 1} parse-test-output-sums-every-namespace-test
  ;; Series 8 (2026-09-04): the first namespace's "Ran 3 tests ... 0
  ;; failures" stood in for a 911-namespace run, so the summary read
  ;; "0 failure(s), 1 error(s)" while three FAIL blocks sat in the middle.
  (testing "counts are the sum over namespaces, not the first match"
    (let [r (verify/parse-test-output multi-namespace-run 1)]
      (is (false? (:passed? r)))
      (is (= 10 (:test-count r)))
      (is (= 20 (:assertion-count r)))
      (is (= 1 (:fail-count r)))
      (is (= 0 (:error-count r))
          "a counted failure is never topped up with a phantom error")))
  (testing "the roll-up line is not counted a second time"
    (is (= 1 (:fail-count (verify/parse-test-output multi-namespace-run 1))))))

(deftest ^{:stratum 1} parse-test-output-names-failing-tests-test
  (testing "every FAIL block is kept with its name, location and detail"
    (let [[block :as failures] (:failures (verify/parse-test-output multi-namespace-run 1))]
      (is (= 1 (count failures)))
      (is (= :fail (:kind block)))
      (is (= "recording-is-a-no-op-without-a-configured-codex" (:test block)))
      (is (= "gap_wiring_test.clj:106" (:location block)))
      (is (str/includes? (:detail block) "actual: (not (= {:entries [], :skipped 0} {:entries [], :torn-lines 0}))"))
      (is (not (str/includes? (:detail block) "Ran 7 tests"))
          "the block stops at the blank line")))
  (testing "an ERROR header without a location parses too"
    (let [output (str "ERROR in (boom-test)\njava.lang.Exception: kaboom\n\n"
                      "Ran 1 tests containing 1 assertions.\n0 failures, 1 errors.\n")
          [block] (:failures (verify/parse-test-output output 1))]
      (is (= :error (:kind block)))
      (is (= "boom-test" (:test block)))
      (is (nil? (:location block)))
      (is (= "java.lang.Exception: kaboom" (:detail block)))))
  (testing "a clean run has no failure blocks"
    (is (= [] (:failures (verify/parse-test-output "Ran 3 tests containing 4 assertions.\n0 failures, 0 errors.\n" 0))))))

(defn- ^{:stratum 1} entered-result
  "verify's :enter phase result when run-tests! returns `test-results`."
  [test-results]
  (let [enter (:enter (phase/get-phase-interceptor {:phase :verify}))
        ctx   (assoc (create-base-context) :phase-config {:phase :verify})]
    (with-redefs-fn {run-tests-var (fn [_ & _opts] test-results)}
      #(get-in (enter ctx) [:phase :result]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} parse-test-output-marks-an-uncounted-exit-test
  ;; Dogfood 2026-12-04: the OOM killer stopped a 7 GB test JVM after seven
  ;; clean projects. The run exited 137 with every count clean, and verify
  ;; reported "0 failure(s), 1 error(s)", naming nothing.
  (testing "given clean counts and a non-zero exit → one error no test reported"
    (let [r (verify/parse-test-output clean-counts oom-killed-exit)]
      (is (= 1 (:error-count r)) "a failed run still never reports 0 errors")
      (is (true? (:uncounted-error? r)))
      (is (= oom-killed-exit (:exit-code r)))))
  (testing "given a failed run with nothing to test → uncounted"
    (is (true? (:uncounted-error? (verify/parse-test-output "nothing to test" 1)))))
  (testing "given output that cannot be parsed → uncounted"
    (is (true? (:uncounted-error? (verify/parse-test-output "Syntax error compiling" 1)))))
  (testing "given counted failures → not uncounted"
    (is (not (:uncounted-error? (verify/parse-test-output multi-namespace-run 1)))))
  (testing "given a run stopped after a FAIL block, before its summary → the block counts"
    (let [r (verify/parse-test-output cut-after-failure oom-killed-exit)]
      (is (not (:uncounted-error? r)))
      (is (= 1 (:fail-count r)))
      (is (= 0 (:error-count r)))
      (is (= ["cut-off-test"] (map :test (:failures r))))))
  (testing "given more failure blocks than verify keeps → every header counts"
    (let [r (verify/parse-test-output cut-after-many-blocks oom-killed-exit)]
      (is (= (inc output-config/max-failure-blocks) (:fail-count r)))
      (is (= 1 (:error-count r)))
      (is (= output-config/max-failure-blocks (count (:failures r))))))
  (testing "given a passing run that printed a failure header → nothing counts"
    (let [r (verify/parse-test-output passing-run-printing-a-header 0)]
      (is (true? (:passed? r)))
      (is (= 0 (:fail-count r)))
      (is (= [] (:failures r)))))
  (testing "given a run stopped in its first namespace after a FAIL block → the block counts"
    (let [r (verify/parse-test-output cut-in-first-namespace oom-killed-exit)]
      (is (not (:uncounted-error? r)))
      (is (not (:parse-error? r)))
      (is (= 1 (:fail-count r)))
      (is (= ["first-test"] (map :test (:failures r))))))
  (testing "given a killed run after a namespace that printed a header → uncounted"
    (let [r (verify/parse-test-output killed-after-printed-header oom-killed-exit)]
      (is (true? (:uncounted-error? r)))
      (is (= 0 (:fail-count r)))
      (is (= [] (:failures r))))))

;------------------------------------------------------------------------------ Enter Tests
(deftest ^{:stratum 2} verify-succeeds-when-tests-pass-test
  (testing "verify phase returns :success when test suite passes"
    (with-passing-tests
      (fn []
        (let [ctx (-> (create-base-context)
                      (assoc :phase-config {:phase :verify}))
              interceptor (phase/get-phase-interceptor {:phase :verify})
              result ((:enter interceptor) ctx)]

          (is (= :success (get-in result [:phase :result :status]))
              "Verify should succeed when all tests pass")

          (is (= 0 (get-in result [:phase :result :metrics :fail-count]))
              "No failures captured in metrics when all tests pass")
          (is (pos? (get-in result [:phase :result :metrics :pass-count]))
              "Pass count captured in metrics"))))))

(deftest ^{:stratum 2} verify-fails-when-tests-fail-test
  (testing "verify phase returns :error when test suite fails"
    (with-failing-tests
      (fn []
        (let [ctx (-> (create-base-context)
                      (assoc :phase-config {:phase :verify}))
              interceptor (phase/get-phase-interceptor {:phase :verify})
              result ((:enter interceptor) ctx)]

          (is (= :error (get-in result [:phase :result :status]))
              "Verify should fail when tests fail")

          (is (some? (get-in result [:phase :result :error :message]))
              "Error message should be present")

          (is (pos? (get-in result [:phase :result :metrics :fail-count]))
              "Fail count captured in metrics when tests fail"))))))

(deftest ^{:stratum 2} verify-reports-the-exit-of-an-uncounted-run-test
  (testing "given clean counts and a signal's exit → the summary names the signal"
    (let [result (entered-result (verify/parse-test-output clean-counts oom-killed-exit))]
      (is (= (messages/t :verify/killed-by-signal {:exit-code oom-killed-exit :signal sigkill})
             (:summary result)))))
  (testing "given another non-zero exit → the summary names the exit code"
    (doseq [exit [1 highest-exit-code]]
      (is (= (messages/t :verify/exited-without-failure {:exit-code exit})
             (:summary (entered-result (verify/parse-test-output clean-counts exit)))))))
  (testing "given an uncounted run → no failing test is counted"
    (let [result (entered-result (verify/parse-test-output clean-counts oom-killed-exit))]
      (is (= :error (:status result)))
      (is (= 0 (get-in result [:metrics :fail-count])))))
  (testing "given a counted failure → it still counts"
    (let [result (entered-result (verify/parse-test-output multi-namespace-run 1))]
      (is (= 1 (get-in result [:metrics :fail-count])))))
  (testing "given a run stopped after a FAIL block → that test counts as failed"
    (let [result (entered-result (verify/parse-test-output cut-after-failure oom-killed-exit))]
      (is (= 1 (get-in result [:metrics :fail-count])))
      (is (= ["cut-off-test"] (map :test (get-in result [:metrics :failures])))))))

(deftest ^{:stratum 2} verify-names-the-compile-error-of-an-uncounted-run-test
  (testing "given a test namespace that did not compile → the summary names its file, line and cause once"
    (is (= (str (messages/t :verify/exited-without-failure {:exit-code 1}) "\n"
                (messages/t :verify/compile-errors) "\n"
                poly-compile-error-cause)
           (:summary (entered-result (verify/parse-test-output uncompiled-namespace-run 1)))))))

(deftest ^{:stratum 2} verify-names-the-workspace-errors-of-an-uncounted-run-test
  (testing "given poly's workspace errors before a clean run of other tests → the summary names each error, without colors, and no warning"
    (is (= (str (messages/t :verify/exited-without-failure {:exit-code 1}) "\n"
                (messages/t :verify/workspace-errors) "\n"
                "Error 107: Missing components in the core project for these interfaces: parser\n"
                "Error 107: Missing components in the tui project for these interfaces: parser")
           (:summary (entered-result (verify/parse-test-output (str (poly-workspace-errors "parser") clean-counts) 1))))))
  (testing "given a workspace error that names a rate-limit interface → the run redirects to implement"
    (let [entered (entered-result (verify/parse-test-output (str (poly-workspace-errors "rate-limit") clean-counts) 1))
          left    (verify/leave-verify (make-leave-ctx entered :implement))]
      (is (str/includes? (get-in entered [:error :message]) "interfaces: rate-limit"))
      (is (= :repair-requested (get-in left [:phase :verdict]))))))

(deftest ^{:stratum 2} verify-lists-each-compile-error-with-its-whole-cause-test
  (let [exited (str (messages/t :verify/exited-without-failure {:exit-code 1}) "\n"
                    (messages/t :verify/compile-errors) "\n")
        summary #(:summary (entered-result (verify/parse-test-output (str clean-counts %) 1)))]
    (testing "given text that names no compiler location → no compile error is listed"
      (is (= (messages/t :verify/exited-without-failure {:exit-code 1})
             (summary "Syntax error in documentation (see example).\n"))))
    (testing "given a cause holding braces and semicolons → it is kept to the line's end"
      (is (= (str exited "Syntax error macroexpanding at (demo/config.clj:3:1). "
                  "clojure.lang.ExceptionInfo: Invalid configuration {:mode :bad}; see docs")
             (summary (str "Syntax error macroexpanding at (demo/config.clj:3:1).; "
                           "clojure.lang.ExceptionInfo: Invalid configuration {:mode :bad}; see docs\n")))))
    (testing "given a :form map in a cause → it stays, with or without poly's trailing form"
      (doseq [cause ["Invalid expansion {:form (demo/call)}; expected a binding vector"
                     "Invalid expansion {:form (do (demo/call))}"]]
        (let [listed (str exited "Syntax error compiling at (demo/a_test.clj:3:1). " cause)]
          (is (= listed (summary (poly-compile-error "demo/a_test.clj:3:1" cause))))
          (is (= listed (summary (str "Syntax error compiling at (demo/a_test.clj:3:1).; " cause "\n"))))
          (testing "and poly's stack trace heading its own line, its form longer than the preview limit"
            (let [form (str/join " " (repeat 200 "(clojure.core/require (quote demo.a-long-test))"))]
              (is (= listed (summary (str "clojure.lang.ExceptionInfo: Error while evaluating form (do " form
                                          ") in class-loader. Cause: java.lang.reflect.InvocationTargetException; "
                                          "Syntax error compiling at (demo/a_test.clj:3:1).; " cause
                                          " {:form (do " form ")}\n"
                                          "\tat polylith.clj.core.test_runner_orchestrator.core$eval_in_project.invoke(core.clj:110)\n")))))))))
    (testing "given a long line that repeats the error's opening with no location → nothing is listed"
      (is (= (messages/t :verify/exited-without-failure {:exit-code 1})
             (summary (str (str/join (repeat 4000 "Syntax error here ")) "\n")))))
    (testing "given two causes at one location, one a prefix of the other → both are listed"
      (is (= (str exited "Syntax error compiling at (demo/a_test.clj:3:1). No such var: demo/foo\n"
                  "Syntax error compiling at (demo/a_test.clj:3:1). No such var: demo/foo-bar")
             (summary (str (poly-compile-error "demo/a_test.clj:3:1" "No such var: demo/foo")
                           (poly-compile-error "demo/a_test.clj:3:1" "No such var: demo/foo-bar"))))))
    (testing "given a cause longer than the preview limit → the list is cut at the limit"
      (let [cause (str/join (repeat (* 2 output-config/verify-error-preview-limit) "x"))]
        (is (= (str exited (subs (str "Syntax error compiling at (demo/a_test.clj:3:1). " cause)
                                 0 output-config/verify-error-preview-limit)
                    output-config/truncated-output-suffix)
               (summary (poly-compile-error "demo/a_test.clj:3:1" cause))))))))

(deftest ^{:stratum 2} a-compile-error-is-never-read-as-a-rate-limit-or-timeout-test
  ;; The compile errors an uncounted run's summary lists are test output: a
  ;; line 429 or a cause that says "timed out" is neither a provider's reply
  ;; nor the runner's deadline, and ending the workflow on it strands a fix.
  (doseq [[given location cause] [["an error at line 429" "demo/a_test.clj:429:3" unresolved-thrown]
                                  ["a cause that says timed out" "demo/a_test.clj:3:1"
                                   "clojure.lang.ExceptionInfo: Connection timed out"]]]
    (testing (str "given " given " → the run redirects to implement")
      (let [entered (entered-result (verify/parse-test-output
                                     (str clean-counts (poly-compile-error location cause)) 1))
            left    (verify/leave-verify (make-leave-ctx entered :implement))]
        (is (str/includes? (get-in entered [:error :message]) location))
        (is (= :repair-requested (get-in left [:phase :verdict]))))))
  (testing "given a run that timed out with a compile error in its output → still a timeout"
    (let [parsed  (verify/parse-test-output
                   (str clean-counts (poly-compile-error "demo/a_test.clj:3:1" unresolved-thrown)) 1)
          entered (entered-result (assoc parsed :passed? false :timed-out? true
                                         :output (messages/t :verify/timed-out
                                                             {:timeout-ms 1 :test-cmd "bb test"})))]
      (is (= :verify/timeout
             (get-in (verify/leave-verify (make-leave-ctx entered :implement)) [:phase :verdict]))))))

(deftest ^{:stratum 2} a-capsule-run-stopped-before-its-summary-is-a-timeout-test
  (doseq [[given output] [["no output" ""] ["output cut short" "Testing demo.a-test\n"]]]
    (testing (str "given a capsule run stopped at its deadline with " given " → a timeout, not a repair")
      (let [stopped (verify/run-tests-in-capsule!
                     (constantly {:data {:stdout output :stderr "" :exit-code 124} :timed-out? true})
                     :executor :env "/workspace" :timeout-ms 1)
            left    (verify/leave-verify (make-leave-ctx (entered-result stopped) :implement))]
        (is (= :verify/timeout (get-in left [:phase :verdict])))))))

(deftest ^{:stratum 2} a-counted-failure-is-never-read-as-a-rate-limit-test
  ;; A counted failure's summary holds test names and counts, never a
  ;; provider's reply, so matching them against the rate-limit pattern ends
  ;; the workflow for a test that only needs fixing.
  (doseq [[given output] [["a failing test named for rate limits" rate-limit-test-failed]
                          ["429 failing tests" failed-429-times]]]
    (testing (str "given " given " → the run redirects to implement")
      (let [entered (entered-result (verify/parse-test-output output 1))
            left    (verify/leave-verify (make-leave-ctx entered :implement))]
        (is (re-find #"429|rate-limit" (get-in entered [:error :message]))
            "the summary holds text the rate-limit pattern matches")
        (is (= :repair-requested (get-in left [:phase :verdict])))))))

(deftest ^{:stratum 2} verify-leads-a-failed-run-with-no-summary-with-its-exit-test
  (testing "given a non-zero exit and no test summary → the summary names the exit, then the output"
    (let [result (entered-result (verify/parse-test-output untested-bricks-report 1))]
      (is (= (str (messages/t :verify/exited-unsummarized {:exit-code 1}) "\n"
                  (str/trim untested-bricks-report))
             (:summary result)))
      (is (true? (get-in result [:metrics :parse-error?]))
          "the summary quotes the output, so it is never read as a rate limit or timeout")))
  (testing "given exit 0 and no test summary → the output could not be parsed"
    (is (str/starts-with? (:summary (entered-result (verify/parse-test-output untested-bricks-report 0)))
                          (messages/t :verify/output-unparseable))))
  (testing "given a non-zero exit and output that mentions 429 → the run redirects to implement"
    (let [entered (entered-result (verify/parse-test-output (str untested-bricks-report "HTTP 429\n") 1))
          left    (verify/leave-verify (make-leave-ctx entered :implement))]
      (is (= :repair-requested (get-in left [:phase :verdict]))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource phase-test-config-resource]
        (f))
      (finally
        (phase/reset-phase-loader!)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.phase-software-factory.verify-failure-modes-test)
  :leave-this-here)
