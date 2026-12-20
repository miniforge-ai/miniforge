;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.interface.capsule-identity
  "Class 1: trusted controller operations. Identity evidence is not action authority."
  (:require [ai.miniforge.control-plane.capsule-observation :as observation]
            [ai.miniforge.kubernetes-target.interface :as target]
            [ai.miniforge.workflow-identity.interface :as identity]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} reservation?
  (m/validator
   [:map {:closed true}
    [:capsule/id uuid?] [:capsule/generation pos-int?] [:task/id uuid?]
    [:cluster-uid target/IdentityText] [:namespace target/IdentityText] [:namespace-uid target/IdentityText]]))

(def ^{:stratum 0 :private true} kind :capsule/identity)

(defn- ^{:stratum 0} verified-owner [{:keys [controller subject envelope attempt]}]
  (let [claims (identity/verified-claims controller subject envelope)]
    (when (and (= :governed (:execution/mode claims))
               (= :capsule (:execution/isolation claims))
               (contains? (:execution/allowed-runtime-classes claims) :k8s)
               (map? attempt)
               (= (select-keys subject [:workflow/id :workflow/identity-digest])
                  (select-keys attempt [:workflow/id :workflow/identity-digest]))
               (uuid? (:workflow/attempt-id attempt))
               (pos-int? (:authority/fence-generation attempt)))
      (select-keys attempt [:workflow/id :workflow/identity-digest :workflow/attempt-id :authority/fence-generation]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reserve
  "Before acquisition, assign a fresh UUID. The host allocates a monotonic
   generation and retains the resulting reservation outside the capsule."
  [placement task-id generation]
  (when (map? placement)
    (let [reservation (assoc placement :task/id task-id :capsule/id (random-uuid)
                              :capsule/generation generation)]
      (when (reservation? reservation) reservation))))

(defn- ^{:stratum 1} expected [{:keys [reservation] :as host} live]
  (when (reservation? reservation)
    (when-let [owner (verified-owner host)]
      (when-let [record (observation/identify reservation live)]
        {:owner owner :id (str (:capsule/id reservation)) :record record}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} issue
  "Seal only a trusted, freshly acquired executor receipt and independent
   provider reads. Never import a stored environment or sign the Job handle."
  [{:keys [controller] :as host} acquired live]
  (when-let [{:keys [owner id record]} (expected host live)]
    (when (observation/acquired? acquired record)
      (identity/bind-record controller owner kind id record))))

(defn ^{:stratum 2} matches?
  "Use protected host state and fresh provider reads before every action.
   Verify containment authority, fences and provider preconditions separately."
  [{:keys [controller] :as host} stored live]
  (boolean
   (when-let [{:keys [owner id record]} (expected host live)]
     (and (map? stored) (= record (dissoc stored :record/binding))
          (identity/record-valid? controller owner kind id stored)))))

(comment ::a-job-name-is-not-a-capsule-identity)
