;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.attested
  "Controller-only publication into an exclusively owned, per-run durable journal."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.event-stream.boundary.publication-input :as input]
            [ai.miniforge.event-stream.commit-model :as model]
            [ai.miniforge.event-stream.journal-record :as record]
            [ai.miniforge.event-stream.journal-storage :as storage]
            [ai.miniforge.event-stream.attested-receipt :as receipt]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} clean-draft? [draft]
  (and (map? draft)
       (not-any? #(contains? draft %) [:record/binding :workflow/identity-digest
                                       :workflow/attempt-id :authority/fence-generation])))

(defn- ^{:stratum 0} candidate [controller owner state scope draft]
  (let [prior (model/recorded state (:event/id draft))
        event (merge draft owner)]
    (if prior
      (receipt/retry-receipt controller owner scope event prior)
      (receipt/new-receipt controller owner state scope event))))

(defn- ^{:stratum 0} checked-history [store controller owner-at scope expected-next]
  (let [records (vals (:committed @(get-in store [:journal :state])))
        ordered (sort-by (comp :event/sequence-number :event) records)]
    (when (and (nat-int? expected-next) (= expected-next (count ordered))
               (every? (partial receipt/retained? controller owner-at scope) ordered))
      (mapv :event ordered))))

(defn- ^{:stratum 0} persist! [store controller owner scope signed]
  (let [receipt (storage/commit! store scope (dissoc signed :event/sequence-number))]
    (cond
      (anomaly/any-anomaly? receipt) receipt
      (and (= signed receipt) (receipt/verified? controller owner receipt)) receipt
      :else (receipt/refused signed))))

(defn- ^{:stratum 0} receipt-sample [controller event]
  ;; Exercise the real binding shape, issuer and key ID without minting a receipt.
  ;; UUIDs and hex SHA-256 fields have fixed widths. Use non-hex signature padding
  ;; and the widest supported counters so the sample cannot be mistaken for evidence.
  (let [owner {:workflow/id (:workflow/id event)
               :workflow/identity-digest (apply str (repeat 64 "0"))
               :workflow/attempt-id (random-uuid)
               :authority/fence-generation Long/MAX_VALUE}
        record (assoc (merge event owner) :event/sequence-number Long/MAX_VALUE)]
    (try+
      (when-let [value (identity/unsigned-record-binding controller owner (:event/type event)
                                                         (str (:event/id event)) record)]
        (assoc record :record/binding (assoc value :binding/signature (apply str (repeat 64 "x")))))
      (catch IllegalArgumentException _ nil))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} portable-draft? [controller draft]
  (let [prepared (when (clean-draft? draft) (input/prepare draft))]
    (boolean
     (when (vector? prepared)
       (let [[scope clean] prepared]
         (when-let [sample (receipt-sample controller clean)]
           (string? (artifact/encode-snapshot (record/wrap-event scope sample)))))))))

(defn- ^{:stratum 1} publish! [store controller owner [scope clean]]
  (let [state (get-in store [:journal :state])]
    (if-not (and state (= scope [:workflow (:workflow/id owner)] (:attested/scope store)))
      (receipt/refused clean)
      (locking state
        (let [signed (candidate controller owner @state scope clean)]
          (if (receipt/verified? controller owner signed)
            (persist! store controller owner scope signed)
            (receipt/refused clean)))))))

(defn- ^{:stratum 1} check-store! [store controller id expected-next owner-at]
  (let [scope [:workflow id]
        accepted? (volatile! false)]
    (try+
      (if-let [events (checked-history store controller owner-at scope expected-next)]
        (let [opened (assoc store :attested/scope scope :attested/history events)]
          (vreset! accepted? true)
          opened)
        (receipt/refused nil))
      (finally (when-not @accepted? (storage/close! store))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} append! [store controller owner draft]
  (let [prepared (if (clean-draft? draft) (input/prepare draft) (receipt/refused nil))]
    (if (anomaly/any-anomaly? prepared) prepared (publish! store controller owner prepared))))

(defn ^{:stratum 2} open! [directory controller id expected-next owner-at]
  (if (and (uuid? id) (fn? owner-at))
    (anomaly/let-ok [store (storage/open! directory)]
      (check-store! store controller id expected-next owner-at))
    (receipt/refused nil)))

(comment ::attested-journal)
