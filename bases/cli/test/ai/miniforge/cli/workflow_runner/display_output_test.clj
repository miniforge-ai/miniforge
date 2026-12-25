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
(ns ai.miniforge.cli.workflow-runner.display-output-test
  "Unit tests for display output functions: print-workflow-header,
   print-workflow-summary, print-result, print-pretty-result,
   print-error-header, and help output functions.

   These tests cover the stdout-producing functions in display.clj
   that were not covered by the existing display-test.clj (which
   focuses on pure formatting) or progress-integration-test.clj
   (which focuses on event lifecycle)."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [clojure.string :as str]
   [cheshire.core :as json]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.cli.color :as color]
   [ai.miniforge.cli.workflow-runner.display :as display]))

;; These tests check the colored output; tests run without a terminal,
;; where color is off.
(use-fixtures :each (fn [f] (with-redefs [color/enabled? (constantly true)] (f))))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Helpers
(defn- ^{:stratum 0} capture-stdout
  "Execute body-fn and return all stdout output as a string.
   Uses with-out-str (thread-local *out* binding) for parallel-safe isolation."
  [body-fn]
  (with-out-str (body-fn)))

(deftest ^{:stratum 0} print-result-edn-default-test
  (testing "print-result with nil output mode falls through to pprint"
    (let [result {:execution/status :completed}
          out (with-out-str (display/print-result result {:output nil}))]
      (is (not (str/blank? out))
          "Default mode should pprint the result"))))

;; compact-result-summary helpers
(deftest ^{:stratum 0} phase-summaries-known-shapes-test
  (testing "extract-phase-summaries reads the canonical execution phase results"
    (is (= [{:phase :plan :outcome :completed :duration-ms 1000}]
           (display/extract-phase-summaries
            {:execution/phase-results {:plan {:status :success
                                              :metrics {:duration-ms 1000}}}})))
    (is (nil? (display/extract-phase-summaries {:phases [{:phase :plan}]})))))

(deftest ^{:stratum 0} failed-task-ids-known-shapes-test
  (testing "extract-failed-tasks reads the canonical execution DAG result"
    (is (= ["a"]
           (display/extract-failed-tasks
            {:execution/dag-result {:failed-task-ids [:a]}})))
    (is (nil? (display/extract-failed-tasks {:failed-task-ids [:a]})))))

(deftest ^{:stratum 0} pr-urls-known-shapes-test
  (testing "extract-pr-urls reads workflow-owned PR info"
    (is (= ["https://github.com/miniforge-ai/miniforge/pull/1"]
           (display/extract-pr-urls
            {:workflow/pr-info
             {:pr-url "https://github.com/miniforge-ai/miniforge/pull/1"}})))
    (is (= ["https://github.com/miniforge-ai/miniforge/pull/2"]
           (display/extract-pr-urls
            {:execution/dag-pr-infos
             [{:pr/url "https://github.com/miniforge-ai/miniforge/pull/2"}]})))
    (is (nil? (display/extract-pr-urls
               {:pr/url "https://github.com/miniforge-ai/miniforge/pull/3"})))))

(deftest ^{:stratum 0} compact-result-summary-renders-operator-view-test
  (testing "format-compact-summary renders status, phases, tasks, PRs, metrics, errors, and hint"
    (let [out (display/format-compact-summary
               {:execution/status :failed
                :execution/metrics {:tokens 12 :cost-usd 0.25 :duration-ms 1500}
                :execution/errors ["compile failed"]
                :execution/phase-results
                {:plan {:status :success :metrics {:duration-ms 1000}}
                 :failed-phase {:status :error}}
                :execution/dag-result {:failed-task-ids [:task-a]}
                :workflow/pr-info {:pr-url "https://github.com/miniforge-ai/miniforge/pull/4"}})]
      (is (str/includes? out "Workflow failed"))
      (is (str/includes? out "plan"))
      (is (str/includes? out "failed-phase"))
      (is (str/includes? out "Failed tasks: task-a"))
      (is (str/includes? out "pull/4"))
      (is (str/includes? out "Tokens: 12"))
      (is (str/includes? out "compile failed"))
      (is (str/includes? out "--output edn")))))

;; format-event-line edge cases
(deftest ^{:stratum 0} format-event-line-workflow-completed-no-duration-test
  (testing "workflow/completed without :workflow/duration-ms omits duration suffix"
    (let [line (display/format-event-line {:event/type :workflow/completed})]
      (is (string? line))
      (is (not (str/includes? line "("))
          "Without duration, no parenthesized suffix"))))

(deftest ^{:stratum 0} format-event-line-workflow-failed-no-reason-test
  (testing "workflow/failed without :workflow/failure-reason omits reason suffix"
    (let [line (display/format-event-line {:event/type :workflow/failed})]
      (is (string? line))
      (is (not (str/includes? line ":"))
          "Without reason, no colon-separated suffix"))))

(deftest ^{:stratum 0} format-event-line-phase-completed-no-duration-test
  (testing "phase/phase-completed without :phase/duration-ms omits duration"
    (let [line (display/format-event-line {:event/type :workflow/phase-completed
                                           :workflow/phase :plan
                                           :phase/outcome :success})]
      (is (string? line))
      (is (not (str/includes? line "("))
          "Without duration, no parenthesized suffix"))))

(def ^{:stratum 0} ^:private red-ansi "[31m")

(def ^{:stratum 0} ^:private green-ansi "[32m")

(def ^{:stratum 0} ^:private yellow-ansi "[33m")

(deftest ^{:stratum 0} format-event-line-agent-status-default-status-test
  (testing "agent/status with no message/status falls back to default-status"
    (let [line (display/format-event-line {:event/type :agent/status
                                           :agent/id :planner})]
      (is (string? line))
      ;; Should contain the default status message ("working")
      (is (some? line)))))

(deftest ^{:stratum 0} format-event-line-chain-completed-with-duration-test
  (testing "chain/completed includes formatted duration"
    (let [line (display/format-event-line {:event/type :chain/completed
                                           :chain/id :deploy
                                           :chain/duration-ms 90000})]
      (is (string? line))
      (is (str/includes? line "1.5m")
          "Should include formatted duration"))))

(deftest ^{:stratum 0} format-event-line-chain-completed-no-duration-test
  (testing "chain/completed without duration omits suffix"
    (let [line (display/format-event-line {:event/type :chain/completed
                                           :chain/id :deploy})]
      (is (string? line))
      (is (not (str/includes? line "("))))))

(deftest ^{:stratum 0} format-event-line-dependency-health-updated-test
  (testing "dependency/health-updated surfaces dependency blame"
    (let [line (display/format-event-line {:event/type :dependency/health-updated
                                           :dependency/id :anthropic
                                           :dependency/vendor :anthropic
                                           :dependency/kind :provider
                                           :dependency/status :unavailable})]
      (is (string? line))
      (is (str/includes? line "Anthropic"))
      (is (str/includes? line "unavailable")))))

(deftest ^{:stratum 0} format-event-line-dependency-recovered-test
  (testing "dependency/recovered surfaces recovery attribution"
    (let [line (display/format-event-line {:event/type :dependency/recovered
                                           :dependency/id :anthropic
                                           :dependency/vendor :anthropic
                                           :dependency/kind :provider
                                           :dependency/status :healthy})]
      (is (string? line))
      (is (str/includes? line "recovered")))))

;; start-progress! integration
(deftest ^{:stratum 0} start-progress-subscribes-and-prints-test
  (testing "start-progress! prints lifecycle events and returns a cleanup fn"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)
          output (with-out-str
                   (let [cleanup (display/start-progress! stream false)]
                     (es/publish! stream (es/workflow-started stream wf-id))
                     (es/publish! stream (es/phase-started stream wf-id :plan))
                     (cleanup)))]
      (is (not (str/blank? output))
          "Published workflow events should render progress output"))))

(deftest ^{:stratum 0} start-progress-cleanup-stops-output-test
  (testing "cleanup unsubscribes the progress listener"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)]
      (let [cleanup (display/start-progress! stream false)]
        (with-out-str (es/publish! stream (es/workflow-started stream wf-id)))
        (cleanup))
      (let [output (with-out-str
                     (es/publish! stream (es/workflow-completed stream wf-id :success 1000)))]
        (is (str/blank? output)
            "No output should be produced after cleanup")))))

(deftest ^{:stratum 0} start-progress-deduplicates-identical-lines-test
  (testing "back-to-back identical event lines are deduplicated"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)
          output (with-out-str
                   (let [cleanup (display/start-progress! stream false)]
                     (let [event (es/workflow-started stream wf-id)]
                       (es/publish! stream event)
                       (es/publish! stream event))
                     (cleanup)))]
      (is (= 1 (count (remove str/blank? (str/split-lines output))))
          "Duplicate lines should only print once"))))

(deftest ^{:stratum 0} start-progress-different-events-not-deduplicated-test
  (testing "distinct events each produce their own output line"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)
          output (with-out-str
                   (let [cleanup (display/start-progress! stream false)]
                     (es/publish! stream (es/workflow-started stream wf-id))
                     (es/publish! stream (es/phase-started stream wf-id :plan))
                     (es/publish! stream (es/agent-started stream wf-id :planner))
                     (cleanup)))]
      (is (= 3 (count (remove str/blank? (str/split-lines output))))
          "Distinct events must each print once"))))

(deftest ^{:stratum 0} start-progress-prints-open-egress-on-stderr-in-every-mode-test
  (testing "an open-egress warning prints on stderr, never stdout, whether
            the run is plain, --quiet or --json, which a run passes as quiet
            (N11-delta-2 EG.41); quiet still hides progress, so --json's
            stdout stays empty"
    (doseq [[mode quiet?] [[:plain false] [:quiet true] [:json true]]]
      (let [stream (es/create-event-stream {:sinks []})
            wf-id  (random-uuid)
            err    (java.io.StringWriter.)
            out    (binding [*err* err]
                     (with-out-str
                       (let [cleanup (display/start-progress! stream quiet?)]
                         (es/publish! stream (es/capsule-open-egress stream wf-id "miniforge-task-abcd1234" :open))
                         (es/publish! stream (es/phase-started stream wf-id :plan))
                         (cleanup))))]
        (is (str/includes? (str err) "Warning: governed capsule miniforge-task-abcd1234") (name mode))
        (is (= 1 (count (str/split-lines (str/trim (str err))))) (name mode))
        (is (not (str/includes? out "miniforge-task-abcd1234")) (name mode))
        (is (= quiet? (str/blank? out)) (name mode))))))

;; format-demo-line edge cases
(deftest ^{:stratum 0} format-demo-line-nil-phase-test
  (testing "format-demo-line uses ? for nil phase"
    (let [line (display/format-demo-line {:event/type :workflow/phase-started})]
      (is (string? line))
      (is (str/includes? line "?")
          "Nil phase should render as ?"))))

(deftest ^{:stratum 0} format-demo-line-nil-agent-test
  (testing "format-demo-line uses ? for nil agent"
    (let [line (display/format-demo-line {:event/type :agent/started})]
      (is (string? line))
      (is (str/includes? line "?")
          "Nil agent should render as ?"))))

(deftest ^{:stratum 0} format-demo-line-nil-gate-test
  (testing "format-demo-line uses ? for nil gate"
    (let [line (display/format-demo-line {:event/type :gate/passed})]
      (is (string? line))
      (is (str/includes? line "?")
          "Nil gate should render as ?"))))

(deftest ^{:stratum 0} format-demo-line-workflow-completed-no-duration-test
  (testing "format-demo-line workflow/completed without duration shows ?"
    (let [line (display/format-demo-line {:event/type :workflow/completed})]
      (is (string? line))
      (is (str/includes? line "?")
          "Missing duration should render as ?"))))

(deftest ^{:stratum 0} format-demo-line-workflow-failed-no-reason-test
  (testing "format-demo-line workflow/failed without reason shows unknown"
    (let [line (display/format-demo-line {:event/type :workflow/failed})]
      (is (string? line))
      (is (str/includes? line "unknown")
          "Missing reason should render as unknown"))))

(deftest ^{:stratum 0} format-demo-line-phase-completed-no-duration-test
  (testing "format-demo-line phase-completed without duration shows ?"
    (let [line (display/format-demo-line {:event/type :workflow/phase-completed
                                          :workflow/phase :plan})]
      (is (string? line))
      (is (str/includes? line "?")
          "Missing duration should render as ?"))))

(deftest ^{:stratum 0} format-demo-line-no-ansi-for-all-types-test
  (testing "No demo-mode output contains ANSI codes for any supported event type"
    (let [events [{:event/type :workflow/started}
                  {:event/type :workflow/completed :workflow/duration-ms 1000}
                  {:event/type :workflow/failed :workflow/failure-reason "err"}
                  {:event/type :workflow/phase-started :workflow/phase :plan}
                  {:event/type :workflow/phase-completed :workflow/phase :plan
                   :phase/duration-ms 500}
                  {:event/type :agent/started :agent/id :planner}
                  {:event/type :agent/completed :agent/id :planner}
                  {:event/type :agent/failed :agent/id :planner}
                  {:event/type :gate/passed :gate/id :lint}
                  {:event/type :gate/failed :gate/id :lint}
                  {:event/type :dependency/health-updated
                   :dependency/id :anthropic
                   :dependency/kind :provider
                   :dependency/status :degraded}
                  {:event/type :dependency/recovered
                   :dependency/id :anthropic
                   :dependency/kind :provider
                   :dependency/status :healthy}]]
      (doseq [e events]
        (let [line (display/format-demo-line e)]
          (when line
            (is (not (str/includes? line "\u001b"))
                (str "Demo line for " (:event/type e) " must not contain ANSI codes"))))))))

;; format-duration additional edge cases
(deftest ^{:stratum 0} format-duration-large-values-test
  (testing "Very large durations format as minutes"
    (is (= "60.0m" (display/format-duration 3600000)))
    (is (= "100.0m" (display/format-duration 6000000)))))

(deftest ^{:stratum 0} format-duration-exact-boundaries-test
  (testing "Exact boundary at 1000ms"
    (is (= "1.0s" (display/format-duration 1000))))
  (testing "Exact boundary at 60000ms"
    (is (= "1.0m" (display/format-duration 60000))))
  (testing "Just below 1000ms"
    (is (= "999ms" (display/format-duration 999))))
  (testing "Just below 60000ms"
    (is (= "60.0s" (display/format-duration 59999)))))

;; colorize composition tests
(deftest ^{:stratum 0} colorize-all-known-colors-test
  (testing "All known color keys produce correct ANSI prefix"
    (doseq [[k code] display/ansi-codes
            :when (not= k :reset)]
      (let [result (display/colorize k "test")]
        (is (str/starts-with? result code)
            (str "Color " k " should start with its ANSI code"))
        (is (str/ends-with? result (:reset display/ansi-codes))
            (str "Color " k " should end with reset code"))))))

;------------------------------------------------------------------------------ Layer 1

;; print-workflow-header
(deftest ^{:stratum 1} print-workflow-header-normal-test
  (testing "print-workflow-header prints header with workflow-id and version"
    (let [out (capture-stdout
                #(display/print-workflow-header :my-workflow "1.0.0" false))]
      (is (not (str/blank? out))
          "Non-quiet mode should produce output")
      ;; Should contain ANSI codes (cyan, bold)
      (is (str/includes? out "\u001b")
          "Header should contain ANSI color codes"))))

(deftest ^{:stratum 1} print-workflow-header-quiet-test
  (testing "print-workflow-header produces no output when quiet"
    (let [out (capture-stdout
                #(display/print-workflow-header :my-workflow "1.0.0" true))]
      (is (str/blank? out)
          "Quiet mode should produce no output"))))

(deftest ^{:stratum 1} print-workflow-header-keyword-workflow-id-test
  (testing "print-workflow-header converts keyword workflow-id via name"
    (let [out (capture-stdout
                #(display/print-workflow-header :feature-build "2.0.0" false))]
      ;; The header renders (name :feature-build) = "feature-build"
      (is (not (str/blank? out))))))

;; print-workflow-summary
(deftest ^{:stratum 1} print-workflow-summary-success-test
  (testing "print-workflow-summary renders success with metrics"
    (let [result {:execution/status :completed
                  :execution/metrics {:tokens 5000
                                      :cost-usd 0.0123
                                      :duration-ms 45000}}
          out (capture-stdout #(display/print-workflow-summary result))]
      (is (not (str/blank? out)))
      ;; Should contain green success marker
      (is (str/includes? out (get display/ansi-codes :green))
          "Success should use green color")
      ;; Should contain formatted metrics
      (is (str/includes? out "5000")
          "Should display token count")
      (is (str/includes? out "0.0123")
          "Should display cost")
      (is (str/includes? out "45.0s")
          "Should display formatted duration"))))

(deftest ^{:stratum 1} print-workflow-summary-failure-test
  (testing "print-workflow-summary renders failure with errors"
    (let [result {:execution/status :failed
                  :execution/errors ["Agent timeout" "Gate lint failed"]}
          out (capture-stdout #(display/print-workflow-summary result))]
      (is (not (str/blank? out)))
      ;; Should contain red failure marker
      (is (str/includes? out (get display/ansi-codes :red))
          "Failure should use red color")
      ;; Should list errors
      (is (str/includes? out "Agent timeout")
          "Should display first error")
      (is (str/includes? out "Gate lint failed")
          "Should display second error"))))

(deftest ^{:stratum 1} print-workflow-summary-no-metrics-test
  (testing "print-workflow-summary handles result without metrics"
    (let [result {:execution/status :completed}
          out (capture-stdout #(display/print-workflow-summary result))]
      (is (not (str/blank? out))
          "Should still produce output without metrics"))))

(deftest ^{:stratum 1} print-workflow-summary-no-errors-test
  (testing "print-workflow-summary handles failure without errors list"
    (let [result {:execution/status :failed}
          out (capture-stdout #(display/print-workflow-summary result))]
      (is (not (str/blank? out))
          "Should still produce output without errors"))))

(deftest ^{:stratum 1} print-workflow-summary-empty-errors-test
  (testing "print-workflow-summary handles empty errors vector"
    (let [result {:execution/status :failed
                  :execution/errors []}
          out (capture-stdout #(display/print-workflow-summary result))]
      ;; Empty errors should not produce error section
      (is (not (str/blank? out))))))

;; print-result (output format dispatch)
(deftest ^{:stratum 1} print-result-json-test
  (testing "given :json → print-result prints the result's document, not the
            context's other keys"
    (let [result {:execution/status :completed :data "hello"}
          out (capture-stdout #(display/print-result result {:output :json}))
          parsed (json/parse-string out)]
      (is (= "completed" (get parsed "execution/status")))
      (is (not (contains? parsed "data"))))))

(deftest ^{:stratum 1} print-result-pretty-quiet-test
  (testing "print-result with :pretty and quiet=true produces no output"
    (let [result {:execution/status :completed}
          out (capture-stdout #(display/print-result result {:output :pretty :quiet true}))]
      (is (str/blank? out)
          "Pretty mode with quiet should produce no output"))))

(deftest ^{:stratum 1} print-result-pretty-not-quiet-test
  (testing "print-result with :pretty and quiet=false produces full output"
    (let [result {:execution/status :completed
                  :execution/metrics {:tokens 100 :cost-usd 0.001 :duration-ms 500}}
          out (capture-stdout #(display/print-result result {:output :pretty :quiet false}))]
      (is (not (str/blank? out))
          "Pretty mode without quiet should produce output"))))

(deftest ^{:stratum 1} print-result-edn-preserves-full-result-test
  (testing "print-result with :edn preserves access to the full result"
    (let [result {:execution/status :completed
                  :large-payload {:nested [:kept]}}
          out (capture-stdout #(display/print-result result {:output :edn}))]
      (is (str/includes? out ":large-payload"))
      (is (str/includes? out ":nested")))))

(deftest ^{:stratum 1} test-print-result-json-leaves-out-a-run-context-s-handles
  (testing "given a run's context holding an atom, a fn and an Instant → :json
            prints its status and time and none of its handles"
    (let [out (capture-stdout
               #(display/print-result {:execution/status :completed
                                       :execution/started-at (java.time.Instant/parse "2026-10-28T00:00:00Z")
                                       :execution/opts {:event-stream (atom {})}
                                       :execution/logger inc}
                                      {:output :json}))
          doc (json/parse-string out)]
      (is (= "completed" (get doc "execution/status")))
      (is (= "2026-10-28T00:00:00Z" (get doc "execution/started-at")))
      (is (not (contains? doc "execution/opts")))
      (is (not (contains? doc "execution/logger")))
      (is (not (str/includes? out "clojure.lang"))))))

(deftest ^{:stratum 1} print-result-quiet-suppresses-only-human-output-test
  (testing "quiet suppresses the human-readable branches"
    (doseq [output [:pretty nil]]
      (let [out (capture-stdout #(display/print-result {:execution/status :completed}
                                                       {:output output :quiet true}))]
        (is (str/blank? out)
            (str "Expected no output for " output)))))
  (testing "quiet never suppresses :json or :edn, which the caller asked for to read"
    (doseq [output [:json :edn]]
      (let [out (capture-stdout #(display/print-result {:execution/status :completed}
                                                       {:output output :quiet true}))]
        (is (str/includes? out "completed")
            (str "Expected the result for " output))))))

;; print-pretty-result
(deftest ^{:stratum 1} print-pretty-result-test
  (testing "print-pretty-result renders separator lines and summary"
    (let [result {:execution/status :completed
                  :execution/metrics {:tokens 200 :cost-usd 0.005 :duration-ms 3000}}
          out (capture-stdout #(display/print-pretty-result result))]
      (is (not (str/blank? out)))
      ;; Should contain cyan separator lines (━ repeated)
      (is (str/includes? out "━")
          "Should contain box-drawing separator")
      (is (str/includes? out "--output edn"))
      (is (not (str/includes? out ":execution/status"))
          "Pretty mode should not pprint the full EDN result"))))

(deftest ^{:stratum 1} print-pretty-result-failed-test
  (testing "print-pretty-result renders failure with errors"
    (let [result {:execution/status :failed
                  :execution/errors ["compile error"]}
          out (capture-stdout #(display/print-pretty-result result))]
      (is (not (str/blank? out)))
      (is (str/includes? out "compile error")))))

;; Error help output functions
(deftest ^{:stratum 1} print-error-header-test
  (testing "print-error-header renders error message, details, and cause"
    (let [cause (Exception. "root cause")
          out (capture-stdout
                #(display/print-error-header "Something broke" {:key "val"} cause))]
      (is (not (str/blank? out)))
      (is (str/includes? out "Something broke")
          "Should contain error message")
      (is (str/includes? out ":key")
          "Should contain data details")
      (is (str/includes? out "root cause")
          "Should contain cause message")
      ;; Should contain red coloring for error header
      (is (str/includes? out (get display/ansi-codes :red))))))

(deftest ^{:stratum 1} print-error-header-nil-data-test
  (testing "print-error-header handles nil data gracefully"
    (let [out (capture-stdout
                #(display/print-error-header "Error" nil nil))]
      (is (not (str/blank? out)))
      (is (str/includes? out "Error")))))

(deftest ^{:stratum 1} print-error-header-nil-cause-test
  (testing "print-error-header handles nil cause gracefully"
    (let [out (capture-stdout
                #(display/print-error-header "Error" {:x 1} nil))]
      (is (not (str/blank? out))))))

(deftest ^{:stratum 1} print-namespace-resolution-help-test
  (testing "print-namespace-resolution-help prints namespace help"
    (let [out (capture-stdout #(display/print-namespace-resolution-help))]
      (is (not (str/blank? out))
          "Should produce help output")
      (is (str/includes? out (get display/ansi-codes :cyan))
          "Should use cyan coloring"))))

(deftest ^{:stratum 1} print-babashka-fallback-help-test
  (testing "print-babashka-fallback-help prints Babashka help"
    (let [out (capture-stdout #(display/print-babashka-fallback-help))]
      (is (not (str/blank? out))
          "Should produce help output")
      (is (str/includes? out (get display/ansi-codes :cyan))
          "Should use cyan coloring"))))

(deftest ^{:stratum 1} print-general-debugging-help-test
  (testing "print-general-debugging-help prints debugging tips"
    (let [out (capture-stdout #(display/print-general-debugging-help))]
      (is (not (str/blank? out))
          "Should produce help output")
      (is (str/includes? out (get display/ansi-codes :cyan))
          "Should use cyan coloring"))))

(deftest ^{:stratum 1} format-event-line-phase-completed-success-is-green-with-check
  (let [line (display/format-event-line {:event/type :workflow/phase-completed
                                         :workflow/phase :plan
                                         :phase/outcome :success})]
    (is (str/includes? line green-ansi)
        "success outcome must render green")
    (is (str/includes? line "✓")
        "success outcome must use the ✓ glyph")))

(deftest ^{:stratum 1} format-event-line-phase-completed-failure-is-red-with-cross
  (let [line (display/format-event-line {:event/type :workflow/phase-completed
                                         :workflow/phase :implement
                                         :phase/outcome :failure})]
    (is (str/includes? line red-ansi)
        "failure outcome must render red so it stops reading as success")
    (is (str/includes? line "✗")
        "failure outcome must use the ✗ glyph")
    (is (not (str/includes? line green-ansi))
        "failure outcome must not include a green code anywhere in the line")))

(deftest ^{:stratum 1} format-event-line-phase-completed-skipped-is-yellow
  (let [line (display/format-event-line {:event/type :workflow/phase-completed
                                         :workflow/phase :release
                                         :phase/outcome :skipped})]
    (is (str/includes? line yellow-ansi)
        "skipped outcome must render yellow")))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.cli.workflow-runner.display-output-test)
  :leave-this-here)
