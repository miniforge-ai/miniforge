;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.recovery-source
  "Verify both subjects, a durable full stop and the exact approved generation."
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.interface.generations :as generations]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pinned [controller subject]
  {:controller controller
   :subject (merge (select-keys controller [:tenant/id :authority/root-id]) subject)})

(defn- ^{:stratum 0} fenced? [root selection]
  (let [{:workflow/keys [id identity-digest] :as owner} (:producer selection)
        stopped (grant/read-identified-run-authority root id identity-digest)]
    (and (= :full-stop (:authority/state stopped))
         (= (:workflow-run/id stopped) id)
         (= (:workflow/identity-digest stopped) identity-digest)
         (= (:authority/fenced-attempt stopped)
            (select-keys owner [:workflow/attempt-id :authority/fence-generation])))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lineage [{:keys [controller read-recovery!]} subject actor]
  (let [proof (read-recovery! actor subject)
        source (select-keys proof [:workflow/id :workflow/identity-digest])
        old (identity/load-admission controller (:workflow/id source))
        new-run (identity/load-admission controller (:workflow/id subject))
        trusted {:source (pinned controller source) :destination (pinned controller subject)
                 :authorization (select-keys proof [:authorization/id :checkpoint/digest])}
        claims (identity/verified-checkpoint-recovery-claims trusted (:identity old) (:identity new-run))]
    (when (and claims (= proof (:identity/recovery-of claims)))
      {:source old :destination new-run :proof proof :claims claims})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verified [{:keys [pin controller read-checkpoint! safe-recovery?] :as host} subject actor]
  (when-let [{:keys [source proof] :as pair} (lineage host subject actor)]
    (let [checkpoint (generations/load-current controller (:workflow/id proof) read-checkpoint!)
          selection (:selection checkpoint)]
      (when (and (= (:checkpoint/digest proof) (get-in selection [:reference :checkpoint/digest]))
                 (fenced? (:root pin) selection)
                 (true? (safe-recovery? actor subject proof source checkpoint)))
        ;; Never propagate copies inspected by the safety port into restoration.
        (let [fresh (generations/load-current controller (:workflow/id proof) read-checkpoint!)]
          (when (= selection (:selection fresh))
            (assoc pair :checkpoint fresh :selection selection)))))))

(comment ::full-stop-only)
