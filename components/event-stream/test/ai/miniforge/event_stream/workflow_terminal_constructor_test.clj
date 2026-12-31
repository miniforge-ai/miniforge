;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.workflow-terminal-constructor-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.messages :as msg]
            [ai.miniforge.event-stream.schema :as schema]
            [ai.miniforge.event-stream.snowflake :as snowflake]
            [ai.miniforge.event-stream.workflow-draft-fixtures :as fixture]
            [ai.miniforge.failure-classifier.interface :as failure]
            [ai.miniforge.response.interface :as response]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} completed [stream workflow-id]
  (events/workflow-completed stream workflow-id :completed 0
                             {:workflow/evidence-bundle-id (random-uuid) :tokens 0 :cost-usd 0.0}))

(defn- ^{:stratum 0} failed
  ([stream workflow-id] (failed stream workflow-id (Exception. "fixture failure")))
  ([stream workflow-id error]
   (events/workflow-failed stream workflow-id error
                           {:failure/class :failure.class/task-code :workflow/failure-phase :opsv/verify})))

(defn- ^{:stratum 0} attributed [opts stream workflow-id]
  (events/workflow-failed stream workflow-id {:message "fixture failure"} opts))

(defn- ^{:stratum 0} error-cases []
  [{:message "fixture failure" :type :fixture}
   (Exception. "fixture failure")
   (response/make-anomaly :anomalies/fault "fixture failure")])

(defn- ^{:stratum 0} verify-reopened [options receipt]
  (let [stream (events/create-current-event-stream options)]
    (is (not (anomaly/anomaly? stream)))
    (when-not (anomaly/anomaly? stream)
      (try+ (is (= [receipt] (events/get-events stream)))
            (finally (events/close-current-event-stream! stream))))))

(def ^{:stratum 0} ^:private cli-cancellation
  {:cancel/requested-by "op@example.invalid" :cancel/source :cli})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} control-action-cancelled [action-id]
  (fn [stream workflow-id]
    (events/workflow-cancelled stream workflow-id
                               (assoc cli-cancellation :cancel/source :control-action
                                      :action/id action-id)
                               5)))

(defn- ^{:stratum 1} verify-current [constructor expected stream options]
  (let [draft (constructor stream (random-uuid))
        receipt (events/publish! stream draft)]
    (is (not (contains? draft :event/sequence-number)))
    (is (not (contains? draft :workflow/status)))
    (is (= expected (select-keys draft (keys expected))))
    (when (contains? (:workflow/error-details draft) :retryable?)
      (is (= (:workflow/retryable? draft) (get-in draft [:workflow/error-details :retryable?]))))
    (is (vector? (events/prepare-current-publication draft)))
    (is (= 0 (:event/sequence-number receipt)))
    (is (= receipt (events/publish! stream draft)))
    (is (= [receipt] (events/get-events stream)))
    (events/close-current-event-stream! stream)
    (is (anomaly/anomaly? (events/publish! stream draft)))
    (verify-reopened options receipt)))

(defn- ^{:stratum 1} verify-refusals [stream _]
  (let [workflow-id (random-uuid)]
    (doseq [status [nil :success :failed :cancelled]]
      (is (anomaly/anomaly? (events/workflow-completed stream workflow-id status))))
    (doseq [draft [(events/workflow-completed stream workflow-id :completed)
                   (events/workflow-completed stream workflow-id :completed 0)
                   (assoc (completed stream workflow-id) :workflow/duration-ms -1)
                   (events/workflow-failed stream workflow-id {:message "fixture failure"})
                   (assoc (failed stream workflow-id) :failure/class :unknown)]]
      (is (anomaly/anomaly? (events/publish! stream draft))))
    (is (empty? (events/get-events stream)))
    (is (= 0 (:event/sequence-number (events/publish! stream (completed stream workflow-id)))))))

(defn- ^{:stratum 1} verify-identity-failure [stream _]
  (let [failure (anomaly/anomaly :unavailable "fixture identity allocation failed" {})]
    (swap! stream assoc :snowflake-generator :fixture)
    (with-redefs [snowflake/next-id! (constantly failure)]
      (is (= failure (completed stream (random-uuid))))
      (is (= failure (failed stream (random-uuid)))))))

(def ^{:stratum 1} ^:private invalid-cancellations
  [[{:cancel/source :cli} 0]
   [{:cancel/requested-by " " :cancel/source :cli} 0]
   [(dissoc cli-cancellation :cancel/source) 0]
   [(assoc cli-cancellation :cancel/source :control-action) 0]
   [(assoc cli-cancellation :cancel/source :unknown) 0]
   [cli-cancellation nil]
   [cli-cancellation -1]
   [nil 0]])

(defn- ^{:stratum 1} cancelled [stream workflow-id]
  (events/workflow-cancelled stream workflow-id cli-cancellation 0))

(deftest ^{:stratum 1} a-cancel-records-its-first-requester
  (let [cs (events/create-control-state)]
    (events/cancel! cs)
    (is (nil? (events/cancellation cs)) "a cancel with no record leaves none")
    (events/cancel! cs cli-cancellation)
    (events/cancel! cs {:cancel/requested-by "later" :cancel/source :tui})
    (is (true? (events/cancelled? cs)))
    (is (= cli-cancellation (events/cancellation cs)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} incomplete-and-contradictory-terminal-facts-fail-closed
  (fixture/with-stream verify-refusals))

(deftest ^{:stratum 2} terminal-diagnostics-preserve-canonical-and-message-less-failures
  (doseq [[error expected]
          (concat
           [[(Exception.) {:workflow/failure-reason (str Exception)
                           :workflow/anomaly-code :anomalies/fault :workflow/retryable? false}]
            [(anomaly/sub-anomaly :unavailable :anomalies.llm/timeout "fixture timeout" {})
             {:workflow/failure-reason "fixture timeout"
              :workflow/anomaly-code :anomalies.llm/timeout :workflow/retryable? true}]
            [(response/make-anomaly :anomalies.llm/timeout "fixture timeout")
             {:workflow/failure-reason "fixture timeout"
              :workflow/anomaly-code :anomalies.llm/timeout :workflow/retryable? true}]
            [(anomaly/anomaly :fault "fixture failure" {})
             {:workflow/failure-reason "fixture failure"
              :workflow/anomaly-code :fault :workflow/retryable? false}]]
           (for [type [:unavailable :timeout]]
             [(anomaly/anomaly type "fixture transient" {})
              {:workflow/failure-reason "fixture transient"
               :workflow/anomaly-code type :workflow/retryable? true}])
           (for [code [:anomalies/busy :anomalies/interrupted]]
             [(response/make-anomaly code "fixture transient")
              {:workflow/failure-reason "fixture transient"
               :workflow/anomaly-code code :workflow/retryable? true}]))]
    (let [constructor (fn [stream workflow-id] (failed stream workflow-id error))
          legacy (constructor (events/create-event-stream {:sinks []}) (random-uuid))]
      (is (= expected (select-keys legacy (keys expected))))
      (fixture/with-stream (partial verify-current constructor expected)))))

(deftest ^{:stratum 2} identity-failures-remain-anomalies-on-both-profiles
  (fixture/with-stream verify-identity-failure)
  (verify-identity-failure (events/create-event-stream {:sinks []}) nil))

(deftest ^{:stratum 2} cancellation-records-n3-refuses-fail-closed-on-both-profiles
  (doseq [[cancellation duration-ms] invalid-cancellations]
    (is (anomaly/anomaly? (events/workflow-cancelled (events/create-event-stream {:sinks []})
                                                     (random-uuid) cancellation duration-ms))
        (pr-str [cancellation duration-ms])))
  (fixture/with-stream
    (fn [stream _]
      (let [workflow-id (random-uuid)]
        (doseq [[cancellation duration-ms] invalid-cancellations]
          (is (anomaly/anomaly? (events/workflow-cancelled stream workflow-id
                                                           cancellation duration-ms))
              (pr-str [cancellation duration-ms])))
        (is (empty? (events/get-events stream)))))))

(deftest ^{:stratum 2} legacy-terminal-payloads-preserve-status-and-diagnostics
  (let [stream (events/create-event-stream {:sinks []})
        workflow-id (random-uuid)
        event (completed stream workflow-id)]
    (is (= :completed (:workflow/status event)))
    (is (= 0 (:workflow/duration-ms event)))
    (is (= 0 (:workflow/tokens event)))
    (is (= 0.0 (:workflow/cost-usd event)))
    (is (uuid? (:workflow/evidence-bundle-id event)))
    (doseq [error (error-cases)]
      (let [event (events/workflow-failed stream workflow-id error)]
        (is (= "fixture failure" (:workflow/failure-reason event)))
        (is (= (msg/t :workflow/failed {:reason "fixture failure"}) (:message event)))
        (is (map? (:workflow/error-details event)))
        (is (= :anomalies/fault (:workflow/anomaly-code event)))
        (is (false? (:workflow/retryable? event)))))
    (let [event (cancelled stream workflow-id)]
      (is (= :workflow/cancelled (:event/type event))
          "a cancel is never folded into :workflow/completed or :workflow/failed (N3)")
      (is (nil? (:workflow/status event)))
      (is (= (:cancel/requested-by cli-cancellation) (:cancel/requested-by event)))
      (is (= (msg/t :workflow/cancelled {:requested-by (:cancel/requested-by cli-cancellation)})
             (:message event))))))

(deftest ^{:stratum 2} test-attribution-survives-both-profiles-and-journal-replay
  (let [opts (failure/event-options {:error/message "Claude 429"})
        extra (assoc-in opts [:failure/attribution :failure/context] "private")
        invalid (assoc-in opts [:failure/attribution :failure/vendor] "private")
        constructor (partial attributed extra)
        stream (events/create-event-stream {:sinks []})
        id (random-uuid)
        legacy (constructor stream id)]
    (is (= :anthropic (get-in opts [:failure/attribution :failure/vendor])))
    (is (= opts (select-keys legacy (keys opts))))
    (is (m/validate schema/WorkflowFailed legacy))
    (is (not (m/validate schema/WorkflowFailed (merge legacy extra))))
    (is (not (contains? (attributed invalid stream id) :failure/attribution)))
    (is (not (contains? (attributed (dissoc opts :failure/class) stream id) :failure/attribution)))
    (fixture/with-stream (partial verify-current constructor opts))))

(deftest ^{:stratum 2} current-terminal-facts-commit-and-replay
  (doseq [:let [action-id (random-uuid)]
          [constructor expected]
          [[completed {:workflow/duration-ms 0 :workflow/tokens 0 :workflow/cost-usd 0.0}]
           [failed {:failure/class :failure.class/task-code
                    :workflow/failure-phase :opsv/verify :workflow/failure-reason "fixture failure"}]
           [cancelled {:event/type :workflow/cancelled :workflow/duration-ms 0
                       :cancel/requested-by (:cancel/requested-by cli-cancellation)
                       :cancel/source :cli}]
           [(control-action-cancelled action-id)
            {:event/type :workflow/cancelled :cancel/source :control-action
             :action/id action-id :workflow/duration-ms 5}]]]
    (fixture/with-stream (partial verify-current constructor expected))))

(comment ::workflow-terminal-constructor-acceptance)
