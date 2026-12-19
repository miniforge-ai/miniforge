;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.attested
  "Controller-only publication into an exclusively owned, per-run durable journal."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.boundary.publication-input :as input]
            [ai.miniforge.event-stream.commit-model :as model]
            [ai.miniforge.event-stream.journal-storage :as storage]
            [ai.miniforge.workflow-identity.interface :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused [event]
  (model/failure :conflict :commit/identity-conflict event))

(defn ^{:stratum 0} verified?
  "The caller supplies the attempt from protected history, never from the event."
  [controller owner event]
  (and (uuid? (:workflow/attempt-id owner))
       (pos-int? (:authority/fence-generation owner))
       (uuid? (:event/id event)) (nat-int? (:event/sequence-number event))
       (= :workflow (:scope/type event))
       (= owner (select-keys event [:workflow/id :workflow/identity-digest
                                        :workflow/attempt-id :authority/fence-generation]))
       (identity/record-valid? controller owner (:event/type event) (str (:event/id event)) event)))

(defn- ^{:stratum 0} clean-draft? [draft]
  (and (map? draft)
       (not-any? #(contains? draft %) [:record/binding :workflow/identity-digest
                                       :workflow/attempt-id :authority/fence-generation])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} candidate [controller owner state scope draft]
  (let [id (:event/id draft)
        prior (model/recorded state id)
        event (merge draft owner)]
    (if prior
      (let [original (:event prior)]
        (when (and (= scope (:scope prior))
                   (verified? controller owner (merge event (select-keys original
                                                                        [:record/binding :event/sequence-number])))
                   (verified? controller owner original))
          original))
      (let [allocated (model/candidate state scope event)]
        (when-not (anomaly/any-anomaly? allocated)
          (identity/bind-record controller owner (:event/type draft) (str id) allocated))))))

(defn- ^{:stratum 1} checked-history [store controller owner-at scope expected-next]
  (let [records (vals (:committed @(get-in store [:journal :state])))
        ordered (sort-by (comp :event/sequence-number :event) records)]
    (when (and (nat-int? expected-next) (= expected-next (count ordered))
               (every? (fn [{:keys [event] :as record}]
                         (and (= scope (:scope record) [:workflow (:workflow/id event)])
                              (verified? controller (owner-at (:event/sequence-number event)) event)))
                       ordered))
      (mapv :event ordered))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} append!
  "Only pass controller-produced drafts, under live dispatch exclusion. Verify the final
   redacted receipt before acknowledging it. The store retains no key or callback."
  [store controller owner draft]
  (if-not (clean-draft? draft)
    (refused nil)
    (let [prepared (input/prepare draft)]
      (if (anomaly/any-anomaly? prepared)
        prepared
        (let [[scope clean] prepared
              state (get-in store [:journal :state])]
          (if-not (= scope [:workflow (:workflow/id owner)] (:attested/scope store))
            (refused clean)
            (locking state
              (let [signed (candidate controller owner @state scope clean)]
                (if-not (verified? controller owner signed)
                  (refused clean)
                  (let [receipt (storage/commit! store scope (dissoc signed :event/sequence-number))]
                    (cond
                      (anomaly/any-anomaly? receipt) receipt
                      (and (= signed receipt) (verified? controller owner receipt)) receipt
                      :else (refused clean))))))))))))

(defn ^{:stratum 2} open!
  "Read a single run directory against independently retained sequence and attempt history.
   The host protects the journal, reconciles uncertain writes and closes every accepted store."
  [directory controller id expected-next owner-at]
  (let [store (storage/open! directory)]
    (if (anomaly/any-anomaly? store)
      store
      (let [scope [:workflow id]
            accepted? (volatile! false)]
        (try
          (if-let [events (and (uuid? id) (fn? owner-at)
                               (checked-history store controller owner-at scope expected-next))]
            (do (vreset! accepted? true)
                (assoc store :attested/scope scope :attested/history events))
            (refused nil))
          (finally (when-not @accepted? (storage/close! store))))))))

(comment ::attested-journal)
