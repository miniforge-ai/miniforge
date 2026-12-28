;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.attested-receipt
  "Attempt-owned workflow receipts for the durable journal."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.commit-model :as model]
            [ai.miniforge.workflow-identity.interface :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} refused [event]
  (model/failure :conflict :commit/identity-conflict event))

(defn- ^{:stratum 0} lifecycle-position? [event]
  (case (:event/type event)
    :workflow/started (zero? (:event/sequence-number event))
    :workflow/resumed (pos? (:event/sequence-number event))
    true))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verified?
  "The caller supplies the attempt from protected history, never from the event."
  [controller owner event]
  (and (uuid? (:workflow/attempt-id owner))
       (pos-int? (:authority/fence-generation owner))
       (uuid? (:event/id event)) (nat-int? (:event/sequence-number event))
       (= :workflow (:scope/type event)) (lifecycle-position? event)
       (= owner (select-keys event [:workflow/id :workflow/identity-digest
                                        :workflow/attempt-id :authority/fence-generation]))
       (identity/record-valid? controller owner (:event/type event) (str (:event/id event)) event)))

(defn ^{:stratum 1} new-receipt [controller owner state scope event]
  (let [allocated (model/candidate state scope event)]
    (when (and (not (anomaly/any-anomaly? allocated)) (lifecycle-position? allocated))
      (identity/bind-record controller owner (:event/type event) (str (:event/id event)) allocated))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retry-receipt [controller owner scope event prior]
  (let [original (:event prior)
        receipt-fields (select-keys original [:record/binding :event/timestamp :event/sequence-number])]
    (when (and (= scope (:scope prior))
               (verified? controller owner (merge event receipt-fields))
               (verified? controller owner original))
      original)))

(defn ^{:stratum 2} retained? [controller owner-at scope {:keys [event] :as record}]
  (and (= scope (:scope record) [:workflow (:workflow/id event)])
       (verified? controller (owner-at (:event/sequence-number event)) event)))

(comment ::receipt)
