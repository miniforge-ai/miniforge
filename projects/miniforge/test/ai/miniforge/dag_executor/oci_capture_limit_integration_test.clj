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
(ns ai.miniforge.dag-executor.oci-capture-limit-integration-test
  "The runtime runner stops a writer that ignores SIGTERM once its output
   passes the capture limit. The SIGKILL comes after a one-second grace
   period, so the test takes over a second and runs here, not with the
   component's tests."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support
    :refer [small-capture-drain stop-deadline-ms]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private term-ignoring-writer-args
  "Arguments to `sh` for a writer only SIGKILL stops. It ignores SIGTERM,
   and SIGPIPE too and loops on past failed writes, because Process.destroy
   closes its stdout: a writer that died of the closed pipe would let the
   test pass without the SIGKILL escalation."
  ["-c" "trap '' TERM PIPE; while :; do echo y; done"])

(def ^{:stratum 0} ^:private shell-runtime
  "A runtime executable the arguments above run under."
  {:runtime/executable "/bin/sh"})

(def ^{:stratum 0} ^:private kill-escalation-slack-ms
  "Wall-clock allowance for stopping a SIGTERM-resistant writer: the
   one-second grace before SIGKILL, plus scheduling."
  5000)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-a-term-ignoring-writer-is-killed-past-the-capture-limit
  (testing "given a writer that ignores SIGTERM and passes the capture limit → the runner fails with the
            output-limit exit code, stopped by the SIGKILL that follows the grace period"
    (with-redefs [runtime-process/drain-stream small-capture-drain]
      (let [started (System/currentTimeMillis)
            result  (apply oci-run/run-runtime-timed stop-deadline-ms shell-runtime term-ignoring-writer-args)
            took    (- (System/currentTimeMillis) started)]
        (is (= runtime-process/output-limit-exit-code (:exit result)))
        (is (< took kill-escalation-slack-ms) (str "returned after " took "ms"))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.oci-capture-limit-integration-test))
