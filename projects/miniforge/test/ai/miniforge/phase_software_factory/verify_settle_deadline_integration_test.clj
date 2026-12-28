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
(ns ai.miniforge.phase-software-factory.verify-settle-deadline-integration-test
  "A local test run that ends near the run's deadline returns by it: its
   output readers share one settle window, and the waits after the test
   process exits or times out end at the deadline (N11 §2.2). Here rather
   than in the component's tests because each run takes 100 ms or more."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.phase-software-factory.messages :as messages]
   [ai.miniforge.phase-software-factory.verify :as verify]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io PipedInputStream PipedOutputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private bounded-drain
  "The component's drain, captured before a test redefines its var."
  subprocess/drain-stream)

(def ^{:stratum 0} ^:private passing-cmd
  "Prints a clojure.test summary that parses as a pass, and exits 0."
  "printf 'Ran 1 tests containing 1 assertions.\\n0 failures, 0 errors.\\n'")

(defn- ^{:stratum 0} took-ms
  "[F's result, the milliseconds it took]."
  [f]
  (let [start (clock/now-ms)
        result (f)]
    [result (- (clock/now-ms) start)]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} drains-closing-after
  "A drain-stream stand-in. Its Nth drain reads a pipe nobody writes to,
   standing in for output a process the tests left behind keeps open, and
   closes it after the Nth of CLOSE-MSES, or never for nil."
  [close-mses]
  (let [calls (atom -1)]
    (fn [_stream opts]
      (let [out      (PipedOutputStream.)
            in       (PipedInputStream. out)
            close-ms (nth close-mses (swap! calls inc))]
        (when close-ms
          (future (Thread/sleep (long close-ms)) (.close out)))
        (bounded-drain in opts)))))

(deftest ^{:stratum 1} test-a-timed-out-run-waits-no-later-than-its-deadline
  (testing "given a command that outlives its timeout and the process tree stop, with the
            run's deadline 500 ms after the timeout → run-tests! returns the timeout by the
            deadline, not after a 5 s wait for the process"
    (let [left (atom [])]
      (try
        (with-redefs-fn {#'verify/destroy-process-tree! (fn [proc] (swap! left conj proc))}
          (fn []
            (let [[result took] (took-ms #(verify/run-tests! "/tmp" :test-cmd "sleep 10" :timeout-ms 300
                                                             :deadline-ms (+ (clock/now-ms) 800)))]
              (is (true? (:timed-out? result)))
              (is (< took 2500) (str "returned after " took " ms")))))
        (finally
          ;; The real stop is back by now: it ends the shell's children too.
          (run! #'verify/destroy-process-tree! @left))))))

(deftest ^{:stratum 1} test-a-run-whose-setup-took-time-waits-no-later-than-its-deadline
  (testing "given a 5 s timeout computed before a setup that left only 300 ms before the
            run's deadline → run-tests! stops the tests by about then, not after the 5 s,
            and reports the deadline, not a timeout"
    (let [[result took] (took-ms #(verify/run-tests! "/tmp" :test-cmd "sleep 10" :timeout-ms 5000
                                                     :deadline-ms (+ (clock/now-ms) 300)))]
      (is (= [true nil] [(:deadline-passed? result) (:timed-out? result)]))
      (is (= (messages/t :verify/deadline-passed-running {:test-cmd "sleep 10"}) (:output result)))
      (is (< took 2500) (str "returned after " took " ms")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-held-open-output-waits-no-later-than-the-runs-deadline
  (testing "given a passing command whose output stays open, with 300 ms left before
            the run's deadline → run-tests! returns by about then, not after the 5 s
            settle window, with the output-unsettled failure"
    (with-redefs [subprocess/drain-stream (drains-closing-after [nil nil])]
      (let [[result took] (took-ms #(verify/run-tests! "/tmp" :test-cmd passing-cmd :timeout-ms 10000
                                                       :deadline-ms (+ (clock/now-ms) 300)))]
        (is (true? (:output-unsettled? result)))
        (is (< took 2500) (str "returned after " took " ms"))))))

(deftest ^{:stratum 2} test-the-output-readers-share-one-settle-window
  (testing "given a 2 s settle window, stdout closing 1.5 s after the start and stderr
            staying open, with no deadline → the two readers wait 2 s between them,
            not 1.5 s and then 2 s more"
    (with-redefs-fn {#'verify/output-settle-ms 2000
                     #'subprocess/drain-stream (drains-closing-after [1500 nil])}
      (fn []
        (let [[result took] (took-ms #(verify/run-tests! "/tmp" :test-cmd passing-cmd :timeout-ms 20000))]
          (is (true? (:output-unsettled? result)))
          (is (< took 2800) (str "returned after " took " ms")))))))

(comment ::verify-settle-deadline-integration-test)
