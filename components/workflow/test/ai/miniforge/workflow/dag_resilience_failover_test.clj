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
(ns ai.miniforge.workflow.dag-resilience-failover-test
  "Tests for rate-limit failover handling, reset-time parsing, and sub-workflow error extraction."
  (:require
   [clojure.test :refer [deftest testing is]]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.workflow.dag-resilience :as resilience]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.self-healing.interface :as self-healing]
   [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.rate-limit-judgment-fixtures :as judgment]
   [ai.miniforge.workflow.runner-defaults :as runner-defaults])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

;; Test fixtures
(defn ^{:stratum 0} ok-result [task-id]
  (dag/ok {:task-id task-id :status :implemented}))

(defn ^{:stratum 0} rate-limit-err [message]
  (dag/err :task-execution-failed message {:task-id :test}))

(defn ^{:stratum 0} generic-err [message]
  (dag/err :task-execution-failed message {:task-id :test}))

(def ^{:stratum 0} switch-cooldown-ms
  "Cooldown the switch double reports: the self-healing default, 30 minutes."
  (.toMillis (java.time.Duration/ofMinutes 30)))

(defn ^{:stratum 0} sub-workflow-result
  "A finished sub-workflow's context, as `run-mini-workflow` reads it: the
   run's execution errors and each phase's result by phase name."
  [execution-errors phase-results]
  {:execution/errors execution-errors
   :execution/phase-results phase-results})

(def ^{:stratum 0} redirects-spent
  "The run's error when its redirects ran out, as `record-redirects-spent`
   records it."
  (messages/t :status/max-redirects-hit {:max-redirects (runner-defaults/max-redirects)}))

(def ^{:stratum 0} weekly-limit-notice
  "The Claude CLI's weekly usage-limit notice. Its reset names a date."
  "You've hit your weekly limit · resets Dec 13, 3pm (UTC)")

(defn ^{:stratum 0} phase-result
  "A phase's entry in `:execution/phase-results`: the phase map its leave
   step returns, with its status and its agent's response."
  [status response & {:as extra}]
  (merge {:status status :result response} extra))

(defn ^{:stratum 0} recording-backend-call
  "Stand-in for `self-healing/record-backend-call!` that appends
   [:record backend success?] to CALLS. The real one writes the backend
   health file under the developer's ~/.miniforge, which runs read when
   choosing a backend. Returns the backend's stats after its first call,
   the shape the real one returns."
  [calls]
  (fn [backend success?]
    (swap! calls conj [:record backend success?])
    (let [successful   (if success? 1 0)
          last-failure (when-not success? (str Instant/EPOCH))]
      {:total-calls      1
       :successful-calls successful
       :success-rate     (double successful)
       :last-failure     last-failure})))

;; handle-rate-limited-batch tests
(deftest ^{:stratum 0} test-handle-rate-limited-no-failover-configured
  (testing "pauses when no allowed-failover-backends configured"
    (let [[logger _] (log/collecting-logger)
          context {}
          decision (resilience/handle-rate-limited-batch
                    context #{:b :c} #{:a} logger)]
      (is (= :pause (:action decision)))
      (is (string? (:reason decision))))))

(deftest ^{:stratum 0} test-handle-rate-limited-auto-switch-disabled
  (testing "pauses when backend-auto-switch is false"
    (let [[logger _] (log/collecting-logger)
          context {:execution/opts
                   {:self-healing {:backend-auto-switch false
                                   :allowed-failover-backends [:openai]}}}
          decision (resilience/handle-rate-limited-batch
                    context #{:b} #{:a} logger)]
      (is (= :pause (:action decision)))
      (is (str/includes? (:reason decision) "disabled")))))

;; parse-reset-instant tests
(deftest ^{:stratum 0} test-parse-reset-instant-absolute-time
  (let [fixed-now (Instant/parse "2026-05-09T20:00:00Z")]
    (with-redefs [clock/now-ms (fn [] (.toEpochMilli fixed-now))]
      (testing "parses 'resets 2pm' using the system timezone"
        (let [text "You've hit your limit · resets 2pm"
              result (resilience/parse-reset-instant text)
              expected (-> (java.time.ZonedDateTime/ofInstant
                            fixed-now
                            (java.time.ZoneId/systemDefault))
                           (.withHour 14)
                           (.withMinute 0)
                           (.withSecond 0)
                           (.withNano 0)
                           (#(if (.isBefore % (java.time.ZonedDateTime/ofInstant
                                               fixed-now
                                               (java.time.ZoneId/systemDefault)))
                               (.plusDays % 1)
                               %))
                           (.toInstant))]
          (is (= expected result))))

      (testing "parses 'resets 2pm (America/Los_Angeles)' with explicit timezone"
        (let [text "You've hit your limit · resets 2pm (America/Los_Angeles)"
              result (resilience/parse-reset-instant text)]
          (is (= (Instant/parse "2026-05-09T21:00:00Z") result))))

      (testing "parses 'resets 2:30pm' with minutes"
        (let [text "resets 2:30pm (America/Los_Angeles)"
              result (resilience/parse-reset-instant text)]
          (is (= (Instant/parse "2026-05-09T21:30:00Z") result)))))))

(deftest ^{:stratum 0} test-parse-reset-instant-relative-time
  (testing "parses 'resets in 30 minutes' against the injected clock"
    (let [fixed-now (Instant/parse "2026-05-09T20:00:00Z")]
      (with-redefs [clock/now-ms (fn [] (.toEpochMilli fixed-now))]
        (is (= (Instant/parse "2026-05-09T20:30:00Z")
               (resilience/parse-reset-instant "resets in 30 minutes")))))))

(deftest ^{:stratum 0} test-parse-reset-instant-no-match
  (testing "returns nil for non-reset text"
    (is (nil? (resilience/parse-reset-instant "Syntax error")))
    (is (nil? (resilience/parse-reset-instant nil)))))

;; handle-rate-limited-batch with reset time waiting
(deftest ^{:stratum 0} test-handle-rate-limited-batch-waits-for-reset
  (testing "waits for reset when reset time is imminent (relative)"
    (let [fake-now (atom (.toEpochMilli (Instant/parse "2026-05-09T20:00:00Z")))
          [logger _] (log/collecting-logger)
          rate-limit-msg "You've hit your limit · resets in 1 seconds"
          results {:b (dag/err :task-execution-failed rate-limit-msg {:task-id :b})}
          sleep-calls (atom [])]
      (with-redefs [clock/now-ms (fn [] @fake-now)]
        (binding [resilience/*sleep!* (fn [wait-ms]
                                        (swap! sleep-calls conj wait-ms)
                                        (swap! fake-now + wait-ms))]
          (let [decision (resilience/handle-rate-limited-batch
                          {} #{:b} #{:a} logger results)]
            (is (= :continue (:action decision)))
            (is (= 1000 (:waited-ms decision)))
            (is (= [1000] @sleep-calls))
            (is (= (.toEpochMilli (Instant/parse "2026-05-09T20:00:01Z"))
                   @fake-now))))))))

(deftest ^{:stratum 0} test-handle-rate-limited-batch-pauses-without-results
  (testing "pauses when no results provided (backward compat)"
    (let [[logger _] (log/collecting-logger)
          decision (resilience/handle-rate-limited-batch
                    {} #{:b} #{:a} logger)]
      (is (= :pause (:action decision))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} recording-backend-switch
  "Stand-in for `self-healing/trigger-backend-switch!` that appends
   [:switch from to] to CALLS instead of persisting a cooldown and a new
   default backend. Returns the real one's
   {:from :to :cooldown-until <Instant> :cooldown-ms}."
  [calls]
  (fn [from to]
    (swap! calls conj [:switch from to])
    {:from           from
     :to             to
     :cooldown-until Instant/EPOCH
     :cooldown-ms    switch-cooldown-ms}))

(deftest ^{:stratum 1} test-extract-sub-workflow-error-from-phase-results
  (testing "extracts error from phase results when execution errors empty"
    (let [result (sub-workflow-result
                  []
                  {:implement {:error {:message "Claude CLI rate limited: You've hit your limit"}}})]
      (is (= "Claude CLI rate limited: You've hit your limit"
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "prefers execution errors when available"
    (let [result (sub-workflow-result
                  [{:message "Exceeded 5 redirects"}]
                  {:implement {:error {:message "some phase error"}}})]
      (is (= "Exceeded 5 redirects"
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "given implement's weekly-limit notice beside the run's error → the notice"
    (let [result (sub-workflow-result
                  [{:message "Exceeded 5 redirects"}]
                  {:implement {:error {:message weekly-limit-notice}}})]
      (is (= weekly-limit-notice
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "given verify's error verify judged not a rate limit → the run's error"
    (let [result (sub-workflow-result [{:message redirects-spent}]
                                      {:verify (judgment/judged-phase judgment/failing-tests-summary false)})
          message (dag-orch/extract-sub-workflow-error result)]
      (is (= redirects-spent message))
      (is (not (resilience/rate-limit-error?
                (dag/err :task-execution-failed message {:task-id :test}))))))

  (testing "given verify's timeout error that reads as a rate limit → the run's error"
    (let [result (sub-workflow-result [{:message redirects-spent}]
                                      {:verify (judgment/timed-out-phase judgment/timeout-reading-as-limit
                                                                         judgment/timeout-limit-match)})]
      (is (= redirects-spent (dag-orch/extract-sub-workflow-error result)))))

  (testing "given a phase error its phase judged a rate limit → that error"
    (let [result (sub-workflow-result [{:message redirects-spent}]
                                      {:implement (judgment/judged-phase judgment/limit-reply true)})]
      (is (= judgment/limit-reply (dag-orch/extract-sub-workflow-error result)))))

  (testing "given implement's error implement judged not a rate limit → that error, which the DAG reads as one"
    (let [result (sub-workflow-result [{:message redirects-spent}]
                                      {:implement (judgment/judged-phase judgment/missed-limit-wording false)})
          message (dag-orch/extract-sub-workflow-error result)]
      (is (= judgment/missed-limit-wording message))
      (is (resilience/rate-limit-error? (dag/err :task-execution-failed message {:task-id :test})))))

  (testing "given a failed phase whose error is only in its result → the result's message"
    ;; Release's executor failure: a failure response with the executor's
    ;; errors under :data, and no phase :error. The executor's message is
    ;; not used: it would read as a model rate limit.
    (let [release-response (response/failure
                            "Release phase failed"
                            {:data {:errors [{:type :pr-create-failed
                                              :message "HTTP 403: API rate limit exceeded"}]}})
          result (sub-workflow-result
                  []
                  {:implement (phase-result :completed (response/success {:code "ok"}))
                   :release (phase-result :failed release-response)})]
      (is (= "Release phase failed"
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "given a failed phase with its own error → that error, not its result's"
    (let [result (sub-workflow-result
                  []
                  {:verify (phase-result :failed (response/failure "Verify agent failed")
                                         :error {:message "Tests failed"})})]
      (is (= "Tests failed"
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "given a review its gates denied, with no error of its own → the gate denial"
    ;; A review that ends :exhausted fails on its gates and sets no error;
    ;; only the response chain records why.
    (let [denial {:reason/code :reason/gate-check-failed
                  :reason/detail "gate review-approved failed: Review not approved"}
          review (phase-result :failed (response/success {:review/decision :rejected})
                               :phase/status :failed
                               :phase/gate-errors [denial])
          result (-> (sub-workflow-result [] {})
                     (assoc :execution/attempt-phase :review
                            :execution/response-chain (response/create :sub-workflow))
                     (lifecycle/process-phase-result :review review merge))]
      (is (= (messages/t :phase/gate-failed-phase {:phase "review"})
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "given a phase whose error is an anomaly → the anomaly's message"
    ;; Review stagnation sets its error as an anomaly, with no :message key.
    (let [stagnation (anomaly/sub-anomaly :exhausted :anomalies.review/stagnation
                                          "Review stagnated" {})
          review (phase-result :failed (response/success {}) :error stagnation)
          result (assoc (sub-workflow-result [] {:review review})
                        :execution/attempt-phase :review)]
      (is (= "Review stagnated"
             (dag-orch/extract-sub-workflow-error result)))))

  (testing "falls back to default message"
    (is (= (messages/t :dag/sub-workflow-failed)
           (dag-orch/extract-sub-workflow-error {})))))

(deftest ^{:stratum 1} test-weekly-limit-notice
  (testing "reads as a rate limit"
    (is (resilience/rate-limit-error?
         (dag/err :task-execution-failed weekly-limit-notice {:task-id :test}))))
  (testing "has no reset instant: its reset names a date, and read as today the wait would end days early"
    (is (nil? (resilience/parse-reset-instant weekly-limit-notice)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-handle-rate-limited-with-allowed-backends
  (testing "records the current backend's failure, then switches to the allowed one"
    (let [[logger _] (log/collecting-logger)
          calls (atom [])
          context {:execution/opts
                   {:self-healing {:backend-auto-switch true
                                   :allowed-failover-backends [:openai]}}}]
      (with-redefs [self-healing/record-backend-call!   (recording-backend-call calls)
                    self-healing/trigger-backend-switch! (recording-backend-switch calls)]
        (is (= {:action :continue :new-backend :openai}
               (resilience/handle-rate-limited-batch context #{:b} #{:a} logger)))
        (is (= [[:record :claude false] [:switch :claude :openai]] @calls))))))
