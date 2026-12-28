;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.capsule-identity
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
  [placement task-id generation]
  (let [reservation (when (map? placement)
                      (assoc placement :task/id task-id :capsule/id (random-uuid)
                             :capsule/generation generation))]
    (when (reservation? reservation) reservation)))

(defn- ^{:stratum 1} expected [{:keys [reservation] :as host} live]
  (let [owner (when (reservation? reservation) (verified-owner host))
        record (when owner (observation/identify reservation live))]
    (when record
      {:owner owner :id (str (:capsule/id reservation)) :record record})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} issue
  [{:keys [controller] :as host} acquired live]
  (let [{:keys [owner id record]} (expected host live)]
    (when (and record (observation/acquired? acquired record))
      (identity/bind-record controller owner kind id record))))

(defn ^{:stratum 2} matches?
  [{:keys [controller] :as host} stored live]
  (let [{:keys [owner id record]} (expected host live)]
    (boolean (and record (map? stored) (= record (dissoc stored :record/binding))
                  (identity/record-valid? controller owner kind id stored)))))

(comment ::a-job-name-is-not-a-capsule-identity)
