;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.generation
  "Select a checkpoint using the qualified admission ledger under host exclusion."
  (:require [ai.miniforge.workflow-identity.admission :as admission]
            [ai.miniforge.workflow-identity.checkpoint :as checkpoint]
            [ai.miniforge.workflow-identity.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} slot [id]
  [:workflow/checkpoint id])

(defn- ^{:stratum 0} context [controller owner admission]
  (let [{:workflow/keys [id identity-digest]} owner
        signed (:identity admission)]
    (when (and signed (= id (get-in signed [:identity/claims :workflow/id]))
               (= identity-digest (:identity/digest signed)))
      {:controller controller :owner owner :envelope signed
       :expected (merge (select-keys controller [:tenant/id :authority/root-id])
                        (select-keys owner [:workflow/id :workflow/identity-digest]))})))

(defn- ^{:stratum 0} selected [id {:ledger/keys [revision entry] :as row}]
  (let [{:keys [producer reference state]} entry]
    (cond
      (= {:ledger/entry nil :ledger/revision nil} row) :checkpoint/absent
      (and (= :committed state) (pos-int? revision) (even? revision)
           (= id (:workflow/id producer)) (uuid? (:workflow/attempt-id producer))
           (pos-int? (:authority/fence-generation producer))
           (schema/digest? (:workflow/identity-digest producer))
           (uuid? (:checkpoint/generation reference))
           (schema/digest? (:checkpoint/digest reference)))
      {:producer producer :reference reference :revision revision})))

(defn- ^{:stratum 0} readback [context reference {:keys [manifest files]}]
  (when-let [copies (checkpoint/verify context reference manifest files)]
    {:manifest manifest :files copies}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} current [{:keys [store ledger]} id]
  (selected id ((:read-entry ledger) store (slot id))))

(defn- ^{:stratum 1} advance! [{:keys [store ledger]} id prior entry]
  (let [key (slot id)
        revision (inc (or prior 0))
        result ((:write-entry! ledger) store key prior entry)]
    (when (and (= revision (:ledger/revision result))
               (= {:ledger/entry entry :ledger/revision revision} ((:read-entry ledger) store key)))
      revision)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-current [controller id read!]
  (when-let [verified-run (and (uuid? id) (fn? read!) (admission/load-admission controller id))]
    (let [{:keys [producer reference] :as selection} (current controller id)]
      (when (map? selection)
        (when-let [trusted (context controller producer verified-run)]
          (when-let [verified (readback trusted reference (read! selection))]
            (when (and (= trusted (context controller producer (admission/load-admission controller id)))
                       (= selection (current controller id)))
              (assoc verified :selection selection))))))))

(defn ^{:stratum 2} commit! [controller owner prior draft files publish!]
  (when-let [trusted (context controller owner (admission/load-admission controller (:workflow/id owner)))]
    (let [id (:workflow/id owner)]
      (when (and (map? draft) (fn? publish!) (some? prior) (= prior (current controller id))
                 (not (contains? draft :checkpoint/generation)))
        (when-let [{:keys [manifest reference]}
                   (checkpoint/prepare trusted (assoc draft :checkpoint/generation (random-uuid)) files)]
          (let [pending {:producer owner :reference reference :state :pending}]
            (when-let [revision (advance! controller id (:revision prior) pending)]
              (when (and (readback trusted reference (publish! manifest files))
                         (= trusted (context controller owner (admission/load-admission controller id)))
                         (advance! controller id revision (assoc pending :state :committed)))
                (let [selection {:producer owner :reference reference :revision (inc revision)}]
                  (when (= selection (current controller id)) selection))))))))))

(comment ::protected-generation)
