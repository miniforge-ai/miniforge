;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.attested-journal-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.event-stream.journal-record :as record]
            [ai.miniforge.event-stream.journal-storage :as storage]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.event-stream.workflow-draft-fixtures :as fixtures]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixture []
  (let [id (random-uuid)
        owner {:workflow/id id :workflow/identity-digest (apply str (repeat 64 "a"))
               :workflow/attempt-id (random-uuid) :authority/fence-generation 1}]
    {:id id :first-owner owner :controller {:issuer "test" :custody (signing/memory-custody)}
     :second-owner (assoc owner :workflow/attempt-id (random-uuid) :authority/fence-generation 2)
     :draft {:event/id (random-uuid) :event/type :workflow/started :event/version "1.0.0"
             :event/timestamp (java.util.Date.) :message "started" :scope/type :workflow
             :workflow/id id :workflow/spec {} :password "fixture-secret" :workflow/intent {}}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} verify-actual-receipts-on-restart
  (support/with-directory
    (fn [directory]
      (let [{:keys [id controller first-owner second-owner draft]} (fixture)
            open! (partial journal/open! directory controller id)
            initial (open! 0 (constantly nil))
            append! (partial journal/append! initial controller first-owner)
            event (try
                    (let [event (append! draft)]
                      (is (= 0 (:event/sequence-number event)))
                      (is (= (redaction/marker) (:password event)))
                      (is (= event (append! draft)))
                      (is (anomaly/any-anomaly? (append! (assoc draft :event/id (random-uuid)))))
                      (is (= event (append! (assoc draft :event/timestamp (java.util.Date. 0)))))
                      (is (anomaly/any-anomaly?
                           (append! (assoc draft :event/timestamp (java.util.Date. 0) :message "changed"))))
                      (is (journal/verified? controller first-owner event))
                      (is (not (journal/verified? controller second-owner event)))
                      (doseq [bad [(assoc event :message "changed") (assoc event :event/sequence-number 1)
                                   (assoc event :event/timestamp (java.util.Date. 0))]]
                        (is (not (journal/verified? controller first-owner bad))))
                      (doseq [bad [(assoc draft :workflow/id (random-uuid))
                                   (assoc draft :workflow/attempt-id (random-uuid))
                                   (assoc-in draft [:workflow/spec :password] "sensitive")
                                   (assoc draft :message "different")
                                   (assoc draft :record/binding {})]]
                        (is (anomaly/any-anomaly? (append! bad))))
                      event)
                    (finally (journal/close! initial)))]
        (is (anomaly/any-anomaly? (open! 0 (constantly first-owner))))
        (is (anomaly/any-anomaly? (open! 1 (constantly second-owner))))
        (let [reopened (open! 1 (constantly first-owner))]
          (try
            (is (= [event] (:attested/history reopened)))
            (let [retry (assoc draft :event/timestamp (java.util.Date. 0))]
              (is (= event (journal/append! reopened controller first-owner retry)))
              (is (anomaly/any-anomaly? (journal/append! reopened controller second-owner retry))))
            (let [resume (-> draft
                             (dissoc :workflow/spec :workflow/intent)
                             (assoc :event/id (random-uuid) :event/type :workflow/resumed
                                    :from-phase :build :from-state :running :skipping [:plan]))
                  receipt (journal/append! reopened controller second-owner resume)]
              (is (= 1 (:event/sequence-number receipt)))
              (is (journal/verified? controller second-owner receipt)))
            (finally (journal/close! reopened))))
        (let [final-store (open! 2 (fn [n] (if (zero? n) first-owner second-owner)))]
          (try (is (= 2 (count (:attested/history final-store))))
               (finally (journal/close! final-store))))))))

(deftest ^{:stratum 1} non-phase-resume-requires-the-new-version
  (support/with-directory
    (fn [directory]
      (let [{:keys [id controller first-owner draft]} (fixture)
            store (journal/open! directory controller id 0 (constantly nil))
            append! (partial journal/append! store controller first-owner)]
        (try
          (fixtures/with-stream
            (fn [stream _]
              (let [event (events/workflow-resumed stream id :paused :workflow/no-phase [])]
                (is (= "1.1.0" (:event/version event)))
                (is (anomaly/any-anomaly? (append! (assoc event :event/version "1.0.0"))))
                (is (anomaly/any-anomaly? (append! event)))
                (is (= 0 (:event/sequence-number (append! draft))))
                (is (= 1 (:event/sequence-number (append! event))))
                (let [phase (assoc event :event/id (random-uuid) :from-phase :plan)]
                  (is (= 2 (:event/sequence-number (append! phase))))))))
          (finally (journal/close! store)))))))

(deftest ^{:stratum 1} authenticated-reopen-rejects-resealed-journal-artifacts
  (let [{:keys [controller id first-owner draft]} (fixture)
        scope [:workflow id]]
    (support/with-directory
      (fn [source]
        (let [initial (journal/open! source controller id 0 (constantly nil))
              event (try (journal/append! initial controller first-owner draft)
                         (finally (journal/close! initial)))]
          (is (journal/verified? controller first-owner event))
          (doseq [altered [(assoc event :message "changed") (dissoc event :record/binding)]]
            (support/with-directory
              (fn [directory]
                (let [value (record/wrap-event scope altered)]
                  (is (= value (artifact/publish! directory value)))
                  (is (= :conflict (:anomaly/type (journal/open! directory controller id 1 (constantly first-owner)))))
                  (let [reopened (storage/open! directory)]
                    (is (not (anomaly/any-anomaly? reopened)))
                    (when-not (anomaly/any-anomaly? reopened)
                      (storage/close! reopened))))))))))))

(comment (fixture))
