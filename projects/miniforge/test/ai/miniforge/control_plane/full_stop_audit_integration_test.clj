;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.full-stop-audit-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-host-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.full-stop :as stop]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.workflow-draft-fixtures :as journal]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} lose-ack! [publish! stream draft]
  (is (zero? (:event/sequence-number (publish! stream draft))))
  (throw+ {:reason :ack-lost}))

(defn- ^{:stratum 0} verify-retry! [failed request stream _]
  (let [confirmed ((:audit/retry! failed))]
    (is (= :recorded (:audit/status confirmed)))
    (is (= request (:audit/receipt confirmed)))
    (is (= confirmed ((:audit/retry! failed))))
    (is (= [request] (events/get-events stream)))
    (is (= :failed (get-in failed [:audit/request :audit/status])))))

(deftest ^{:stratum 0} test-no-stream-access-without-verified-action
  (let [{:keys [host action]} (fixture/setup)
        consulted? (atom false)
        record! (stop/request-recorder host #(reset! consulted? true))]
    (is (anomaly/anomaly? (record! (assoc action :action/id (random-uuid)))))
    (is (false? @consulted?))))

(defn- ^{:stratum 0} wrong-receipt [_ draft]
  (assoc draft :event/sequence-number 0 :action/id (random-uuid)))

(defn- ^{:stratum 0} verify-retry-scope! [stream _]
  (let [{:keys [host action]} (fixture/setup)
        checks (atom 0)
        authenticate! (fn [] (swap! checks inc) ((:authenticate! host)))
        online? (atom false)
        journal! #(if @online? stream (throw+ {:reason :unavailable}))
        record! (stop/request-recorder (assoc host :authenticate! authenticate!) journal!)
        failed (record! action)]
    (is (= :audit/unavailable (get-in failed [:audit/request :audit/reason])))
    (reset! online? true)
    (let [receipt (:audit/receipt ((:audit/retry! failed)))]
      (is (= action (select-keys receipt (keys action))))
      (is (= [receipt] (events/get-events stream)))
      (is (= 1 @checks)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-outage! [stream _]
  (let [{:keys [host action]} (fixture/setup)
        legacy (events/create-event-stream {:sinks []})
        active (atom legacy)
        record! (stop/request-recorder host #(deref active))
        failed (record! action)
        retry! (:audit/retry! failed)]
    (is (= :audit/no-current-stream (get-in failed [:audit/request :audit/reason])))
    (is (empty? (events/get-events legacy)))
    (reset! active stream)
    (with-redefs [events/publish-persisted! wrong-receipt]
      (is (= :audit/unconfirmed (:audit/reason (retry!)))))
    (is (empty? (events/get-events stream)))
    (is (= :recorded (:audit/status (retry!))))
    (is (= 1 (count (events/get-events stream))))))

(defn- ^{:stratum 1} verify-lost-ack! [stream options]
  (let [{:keys [host action receipt]} (fixture/setup)
        active (atom stream)
        record! (stop/request-recorder host #(deref active))
        failed (with-redefs [events/publish-persisted! (partial lose-ack! events/publish-persisted!)]
                 (record! action))
        [request] (events/get-events stream)]
    (is (= :failed (get-in failed [:audit/request :audit/status])))
    (is (= receipt (:authorization/evidence failed)))
    (is (= action (select-keys request (keys action))))
    (is (= (:approval/approvers receipt) (get-in request [:action/approval :approvers])))
    (is (not-any? #(contains? request %) [:access :record/binding :mfa?]))
    (events/close-current-event-stream! stream)
    (journal/with-options options
      (fn [reopened opts]
        (reset! active reopened)
        (verify-retry! failed request reopened opts)))))

(deftest ^{:stratum 1} test-outage-retry-only-journals-the-original-request
  (journal/with-stream verify-retry-scope!))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-unavailable-journal-and-foreign-receipt-never-confirm-publication
  (journal/with-stream verify-outage!))

(deftest ^{:stratum 2} test-acknowledgment-loss-replays-the-exact-draft-after-reopen
  (journal/with-stream verify-lost-ack!))

(comment (clojure.test/run-tests 'ai.miniforge.control-plane.full-stop-audit-integration-test))
