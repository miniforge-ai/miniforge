;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.effect-transaction.record
  "Validation and durable lifecycle changes for effect transactions."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.envelope-signature :as envelope-signature]
   [ai.miniforge.effect-transaction.messages :as msg]
   [ai.miniforge.effect-transaction.schema :as schema]
   [ai.miniforge.effect-transaction.store :as store]
   [ai.miniforge.execution-grant.interface :as grant]
   [malli.core :as m]
   [malli.error :as me])
  (:import
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} valid?
  "True when `t` satisfies the closed EffectTransaction schema."
  [t]
  (m/validate schema/EffectTransaction t))

(defn ^{:stratum 0} lifecycle-position
  "Identify a transaction and its current lifecycle state."
  [t]
  {:effect/id (:effect/id t)
   :effect/state (:effect/state t)})

(defn- ^{:stratum 0} invalid
  [message t]
  (anomaly/sub-anomaly :invalid-input
                       :anomalies.effect-transaction/invalid
                       message
                       {:explain (me/humanize (m/explain schema/EffectTransaction t))}))

(defn ^{:stratum 0} wrong-state
  "Return a lifecycle-position conflict for an internal coordinator."
  [message data]
  (anomaly/sub-anomaly :conflict
                       :anomalies.effect-transaction/wrong-state
                       message
                       data))

(defn ^{:stratum 0} unresolved
  "Return a transient unavailable result without changing the record."
  [message data]
  (anomaly/sub-anomaly :unavailable
                       :anomalies.effect-transaction/unresolved
                       message
                       data))

(defn- ^{:stratum 0} normalize-instant
  [value]
  (if (instance? Date value)
    (.toInstant ^Date value)
    value))

(defn- ^{:stratum 0} proposal-fields
  [{:keys [effect-id effect-class grant-id envelope-id proposal]}]
  {:effect/id (if (some? effect-id) effect-id (random-uuid))
   :effect/class effect-class
   :effect/grant-id grant-id
   :effect/envelope-id envelope-id
   :effect/proposal (or proposal {})})

(defn- ^{:stratum 0} proposal-allowed? [{:keys [effect/class effect/id effect/proposal]}]
  (or (not (grant/policy-apply-authority-required? class proposal))
      (grant/valid-policy-apply-proposal? class id proposal)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} confirm-unowned! [dir expected]
  (let [id (when (and (map? expected) (not (record? expected)) (not (sorted? expected)))
             (:effect/id expected))
        refuse #(unresolved (msg/t :confirmation/refused) (cond-> {:reason %} (uuid? id) (assoc :effect/id id)))]
    (cond
      (not (and (string? dir) (.isAbsolute (java.io.File. ^String dir)) (neg? (.indexOf ^String dir (int 0)))))
      (refuse :invalid-directory)
      (not (uuid? id)) (refuse :invalid-expected)
      (contains? expected :effect/owner-store-id) (refuse :owned)
      :else
      (let [published (store/read-record dir id)]
        (cond
          (anomaly/anomaly? published) (refuse :read-failed)
          (nil? published) (refuse :missing)
          (not (valid? published)) (refuse :invalid-record)
          (contains? published :effect/owner-store-id) (refuse :owned)
          (not= published expected) (refuse :mismatch)
          :else (let [confirmed (store/confirm-exact! dir published)]
                  (if (= published confirmed) confirmed (refuse :confirmation-failed))))))))

(defn ^{:stratum 1} next-record [t changes now]
  (assoc (merge t changes) :effect/updated-at (normalize-instant now)))

(defn ^{:stratum 1} propose!
  "Record an irreversible effect durably before anything happens."
  ([{:keys [dir] :as opts}]
   (if (nil? dir)
     (anomaly/sub-anomaly :invalid-input
                          :anomalies.effect-transaction/no-store-dir
                          (msg/t :proposal/no-store)
                          {})
     (propose! dir opts (Instant/now))))
  ([dir {:keys [envelope] :as opts} ^Instant now]
   (let [at (normalize-instant now)
         t (assoc (proposal-fields opts) :effect/state :proposed :effect/at at :effect/updated-at at)
         t (cond-> t envelope (-> (assoc :effect/envelope envelope) envelope-signature/bind))]
     (cond
       (anomaly/anomaly? t) t
       (not (proposal-allowed? t))
       (anomaly/anomaly :invalid-input (msg/t :proposal/policy-apply-binding-required) {:effect/id (:effect/id t)})
       (valid? t) (store/create! dir t)
       :else (invalid (msg/t :record/input-invalid) t)))))

(defn ^{:stratum 1} save-signed-proposal!
  "Publish a signed proposal, or replace the exact supplied proposed record.
   The trusted caller verifies that a replacement describes the same work."
  [dir expected {:keys [envelope owner-store-id] :as opts} now]
  (let [at (normalize-instant now)
        fields (proposal-fields opts)
        t (cond-> (assoc fields :effect/state :proposed :effect/at (get expected :effect/at at)
                                :effect/updated-at at :effect/envelope envelope)
            owner-store-id (assoc :effect/owner-store-id owner-store-id))]
    (if (and expected
             (not= [(:effect/id expected) (:effect/class expected) (:effect/state expected) (:effect/owner-store-id expected)]
                   [(:effect/id t) (:effect/class t) :proposed owner-store-id]))
      (wrong-state (msg/t :commit/not-proposed) (lifecycle-position expected))
      (anomaly/let-ok [signed (envelope-signature/bind t true)
                       bound? (envelope-signature/check-binding signed)]
        (cond
          (not bound?) (anomaly/anomaly :unauthorized (msg/t :grant/recheck-failed {:outcome "envelope-unsigned"}) {})
          (not (proposal-allowed? signed))
          (anomaly/anomaly :invalid-input (msg/t :proposal/policy-apply-binding-required) {:effect/id (:effect/id signed)})
          (not (valid? signed)) (invalid (msg/t :record/input-invalid) signed)
          expected (store/transition! dir expected signed)
          :else (store/create! dir signed))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} advance!
  "Compare-and-set `changes` against the exact durable value of `t`."
  [dir t changes ^Instant now]
  (if (not= (:effect/id t) (get changes :effect/id (:effect/id t)))
    (store/identity-conflict t changes)
    (let [t' (next-record t changes now)]
      (if (valid? t')
        (store/transition! dir t t')
        (invalid (msg/t :record/change-invalid) t')))))
