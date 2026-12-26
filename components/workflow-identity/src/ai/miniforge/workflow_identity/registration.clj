;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.registration
  "One immutable admission record per workflow UUID. Execution-grant owns live fencing."
  (:require [ai.miniforge.workflow-identity.inputs :as inputs]
            [ai.miniforge.workflow-identity.recovery :as recovery]
            [ai.miniforge.workflow-identity.schema :as schema]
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

(defn- ^{:stratum 1} write! [{:keys [store ledger] :as controller} claims consume! verify]
  (let [id (:workflow/id claims)
        key (slot id)]
    (when (and (= (:tenant/id controller) (:tenant/id claims))
               (= (:authority/root-id controller) (:authority/root-id claims))
               (qualified? controller)
               (= 1 (:ledger/revision ((:write-entry! ledger) store key nil {:workflow/id id :state :reserved})))
               (true? (consume!)))
      (when-let [signed (seal/issue controller (str (java.time.Instant/now)) claims)]
        (let [subject (expected controller id (:identity/digest signed))]
          (when (and (= claims (verify subject signed))
                     (= 2 (:ledger/revision ((:write-entry! ledger) store key 1 signed))))
            signed))))))

(defn- ^{:stratum 1} verifier [controller source permit]
  (let [{:workflow/keys [id identity-digest]} permit
        trusted {:controller controller :subject (expected controller id identity-digest)}
        approval (select-keys permit [:authorization/id :checkpoint/digest])]
    (fn [subject signed]
      (recovery/verified-claims {:source trusted :authorization approval
                                 :destination {:controller controller :subject subject}}
                                source signed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} register!
  "Consume the UUID before signing. A crash or uncertain acknowledgement never allows reissue."
  [controller claims]
  (when (inputs/issuable? claims)
    (when-let [signed (write! controller claims (constantly true) (partial seal/verified-claims controller))]
      (when (= signed (lookup controller (:workflow/id claims))) signed))))

(defn ^{:stratum 2} register-recovery!
  "Only the qualified recovery coordinator supplies the permit and the one-shot consumption."
  [controller source permit consume!]
  (let [id (:destination/id permit)
        claims (assoc (:identity/claims source) :workflow/id id :identity/recovery-of (dissoc permit :destination/id))]
    (when (and (= :governed (:execution/mode claims)) (schema/claims? claims)
               (= (:identity/digest source) (:workflow/identity-digest permit))
               (= source (lookup controller (:workflow/id permit))))
      (when-let [signed (write! controller claims consume! (verifier controller source permit))]
        (when (= signed (lookup controller id)) signed)))))

(comment (lookup {} (random-uuid)))
