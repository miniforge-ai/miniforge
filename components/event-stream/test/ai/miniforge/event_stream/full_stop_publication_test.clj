;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.full-stop-publication-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.workflow-draft-fixtures :as journal]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} request [stream]
  (let [id (random-uuid)
        draft (events/create-event-draft stream :control-action/requested id "Contain this run")
        at (java.time.Instant/parse "2026-12-19T00:00:00.123456789Z")]
    (assoc draft :scope/type :workflow :action/id (random-uuid) :action/type :full-stop
           :action/timestamp at :action/justification "Contain runaway load"
           :action/requester {:principal "operator" :listener-id (random-uuid) :capability :control}
           :action/target {:target-id id :target-type :workflow
                           :target-context {:workflow/identity-digest (format "%064x" 1)}}
           :action/approval {:approval-status :approved :required-approvers 1
                             :approvers [{:principal "incident-lead" :timestamp at :decision :approved}]})))

(defn- ^{:stratum 0} verify-replay! [draft receipt stream _options]
  (is (= [receipt] (events/get-events stream)))
  (is (= receipt (events/publish! stream draft)))
  (is (anomaly/anomaly? (events/publish! stream (assoc draft :action/id (random-uuid)))))
  (is (= [receipt] (events/get-events stream))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reject-invalid! [stream _options]
  (let [draft (request stream)
        digest (get-in draft [:action/target :target-context :workflow/identity-digest])
        vote (first (get-in draft [:action/approval :approvers]))]
    (doseq [[path value] [[[:action/type] :cancel] [[:action/id] nil] [[:action/justification] " "]
                          [[:action/requester :capability] :observe] [[:action/approval :approval-status] :pending]
                          [[:action/approval :required-approvers] 2]
                          [[:action/approval :approvers] [vote vote]]
                          [[:action/target :target-id] (random-uuid)] [[:scope/type] :repo]
                          [[:action/target :target-context :workflow/identity-digest] "wrong"]
                          [[:action/target :target-context :workflow/identity-digest] (str digest "\n")]
                          [[:action/result] {:status :success}] [[:action/parameters] {}]
                          [[:action/requester :principal] "AKIAIOSFODNN7EXAMPLE"]]]
      (is (anomaly/any-anomaly? (events/publish! stream (assoc-in draft path value))) (str path)))
    (is (empty? (events/get-events stream)))
    (is (= 0 (:event/sequence-number (events/publish! stream draft))))))

(defn- ^{:stratum 1} record-request! [stream options]
  (let [draft (request stream)
        receipt (events/publish! stream draft)
        roles {:operator {:workflows #{:full-stop}}}
        operator (assoc (:action/requester draft) :role :operator)]
    (is (= 0 (:event/sequence-number receipt)))
    (is (false? (:authorized? (events/authorize-action roles receipt operator))))
    (events/close-current-event-stream! stream)
    (journal/with-options options (partial verify-replay! draft receipt))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-rejected-full-stop-requests-do-not-reserve-sequences
  (journal/with-stream reject-invalid!))

(deftest ^{:stratum 2} test-durable-receipt-is-idempotent-and-never-authority
  (journal/with-stream record-request!))

(comment (clojure.test/run-tests 'ai.miniforge.event-stream.full-stop-publication-test))
