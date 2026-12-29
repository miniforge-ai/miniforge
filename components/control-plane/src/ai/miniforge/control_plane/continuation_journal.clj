;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.continuation-journal
  "Compare the complete recovered stream with independently protected history."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} draft [clock id context {:keys [reference]}]
  (let [message (messages/t :workflow-continuation/resumed reference)
        base (select-keys context [:from-state :from-phase :skipping])
        event (assoc base :workflow/id id :event/id (random-uuid) :event/type :workflow/resumed
                     :event/timestamp (Date/from (clock)) :scope/type :workflow :message message)]
    ;; N3 section 3.21 pins no-phase to 1.1.0. Authenticate the identifiers in
    ;; the signed message and retain the typed reference independently.
    (if (= :workflow/no-phase (:from-phase context))
      (assoc event :event/version "1.1.0")
      (assoc event :event/version "1.2.0" :checkpoint/reference reference))))

(defn- ^{:stratum 0} ordered? [history]
  (let [starts (map first (partition-by first history))
        owners (map first starts)
        fences (map :authority/fence-generation owners)]
    (and (every? pos-int? fences) (apply < fences)
         (apply distinct? (map :workflow/attempt-id owners))
         (every? #(= :workflow/resumed (:event/type (second %))) (rest starts)))))

(defn- ^{:stratum 0} inspect! [{:keys [controller directory]} id history action]
  (let [store (journal/open! (directory id) controller id (count history) #(first (get history %)))]
    (when-not (anomaly/any-anomaly? store)
      (let [closed (volatile! nil)
            value (try+
                    (when (= (:attested/history store) (mapv second history))
                      (action store))
                    (finally (vreset! closed (journal/close! store))))]
        (when-not (anomaly/any-anomaly? @closed) value)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} confirmed? [host prior history]
  (let [run [:workflow/id :workflow/identity-digest]]
    (and (vector? history) (seq history) (= prior (first (peek history)))
         (= :workflow/started (:event/type (second (first history))))
         (every? (fn [[owner event :as pair]]
                   (and (vector? pair) (= 2 (count pair))
                        (= (select-keys prior run) (select-keys owner run))
                        (not (contains? #{:workflow/completed :workflow/failed :workflow/cancelled}
                                        (:event/type event)))))
                 history)
         (ordered? history)
         (true? (inspect! host (:workflow/id prior) history (constantly true))))))

(defn ^{:stratum 1} publish! [{:keys [controller retain-resume!] :as host} history owner event reference]
  (let [receipt (inspect! host (:workflow/id owner) history #(journal/append! % controller owner event))]
    (and (journal/verified? controller owner receipt)
         (= (count history) (:event/sequence-number receipt))
         (= event (select-keys receipt (keys event)))
         (true? (retain-resume! owner receipt reference)))))

(comment ::authenticated-history)
