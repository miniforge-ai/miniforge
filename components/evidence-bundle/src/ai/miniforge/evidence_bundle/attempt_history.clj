;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.attempt-history
  "Authenticate the exact runtime observations supplied by the protected controller."
  (:require [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observation? [claims owner observation]
  (and (uuid? (:workflow/attempt-id owner))
       (= owner (select-keys observation (keys owner)))
       (= (:workflow/id owner) (:workflow/id claims))
       (= (:execution/mode claims) (:evidence/execution-mode observation))
       (contains? (:execution/allowed-runtime-classes claims) (:evidence/runtime-class observation))
       (string? (:evidence/runtime-id observation)) (not (str/blank? (:evidence/runtime-id observation)))
       (= (:execution/constraints-digest claims) (:execution/constraints-digest observation))))

(defn- ^{:stratum 0} ordered? [owners]
  (and (vector? owners) (seq owners)
       (let [generations (map :authority/fence-generation owners)]
         (and (every? pos-int? generations) (apply < generations)))
       (apply distinct? (map :workflow/attempt-id owners))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe
  "Sign an independently checked substrate observation. Never use requested configuration."
  [{:keys [controller expected envelope]} owner runtime]
  (let [claims (identity/verified-claims controller expected envelope)
        subject (select-keys expected [:workflow/id :workflow/identity-digest])
        observation (when (and (map? runtime) (map? owner)) (merge owner runtime))]
    (when (and claims observation (= subject (select-keys owner (keys subject)))
               (observation? claims owner observation)
               (= #{:evidence/execution-mode :evidence/runtime-class :evidence/runtime-id
                    :execution/constraints-digest} (set (keys runtime))))
      (identity/bind-record controller owner :evidence/runtime (str (:workflow/attempt-id owner)) observation))))

(defn- ^{:stratum 1} authentic? [controller subject claims owner observation]
  (and (= subject (select-keys owner [:workflow/id :workflow/identity-digest]))
       (observation? claims owner observation)
       (identity/record-valid? controller owner :evidence/runtime (str (:workflow/attempt-id owner)) observation)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verified-fields
  "Obtain subject, envelope, owners and observations from protected records outside the bundle."
  [{:keys [controller expected envelope owners observations]}]
  (when-let [claims (identity/verified-claims controller expected envelope)]
    (let [subject (select-keys expected [:workflow/id :workflow/identity-digest])]
      (when (and (ordered? owners) (vector? observations) (= (count owners) (count observations))
                 (every? true? (map (partial authentic? controller subject claims) owners observations)))
        {:workflow/identity-digest (:workflow/identity-digest subject)
         :evidence/attempts observations
         :evidence/execution-mode (:execution/mode claims)
         :workflow/spec-digest (:workflow/spec-digest claims)
         :policy/digest (:policy/digest claims)}))))

(comment ::attempt-history)
