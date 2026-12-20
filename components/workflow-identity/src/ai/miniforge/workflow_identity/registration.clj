;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.registration
  "One immutable admission record per workflow UUID. Execution-grant owns live fencing."
  (:require [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} qualified?
  "The trusted host must independently establish isolation, custody, rollback protection and revision semantics."
  [{:keys [qualified-target? store custody ledger] :as controller}]
  (let [{:keys [durable? one-based-contiguous? read-entry write-entry!]} ledger]
    (and (some? store) (some? custody)
         (fn? read-entry) (fn? write-entry!) (fn? durable?) (fn? qualified-target?)
         (fn? one-based-contiguous?) (true? (one-based-contiguous? store))
         (true? (durable? store)) (true? (qualified-target? controller)))))

(defn- ^{:stratum 0} slot [id]
  [:workflow/identity id])

(defn- ^{:stratum 0} expected [controller id digest]
  (assoc (select-keys controller [:tenant/id :authority/root-id])
         :workflow/id id :workflow/identity-digest digest))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} lookup
  "Only the first publication is admissible. A reservation, later rewrite or lost key refuses."
  [{:keys [store ledger] :as controller} id]
  (when (and (uuid? id) (qualified? controller))
    (let [{:ledger/keys [entry revision]} ((:read-entry ledger) store (slot id))
          subject (expected controller id (:identity/digest entry))]
      (when (and (= 2 revision) (seal/verified-claims controller subject entry))
        entry))))

(defn- ^{:stratum 1} reserve! [{:keys [store ledger]} id]
  (= 1 (:ledger/revision ((:write-entry! ledger) store (slot id) nil {:workflow/id id :state :reserved}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} register!
  "Consume the UUID before signing. A crash or uncertain acknowledgement never allows reissue."
  [{:keys [store ledger] :as controller} claims]
  (let [id (:workflow/id claims)]
    (when (and (schema/claims? claims) (not (contains? claims :identity/recovery-of))
               (= (:tenant/id controller) (:tenant/id claims))
               (= (:authority/root-id controller) (:authority/root-id claims))
               (qualified? controller) (reserve! controller id))
      (when-let [signed (seal/issue controller (str (java.time.Instant/now)) claims)]
        (when (and (seal/verified-claims controller (expected controller id (:identity/digest signed)) signed)
                   (= 2 (:ledger/revision ((:write-entry! ledger) store (slot id) 1 signed)))
                   (= signed (lookup controller id)))
          signed)))))

(comment (lookup {} (random-uuid)))
