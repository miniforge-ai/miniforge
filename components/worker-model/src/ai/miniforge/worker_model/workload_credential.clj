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
(ns ai.miniforge.worker-model.workload-credential
  "Opaque model credentials issued by trusted workload setup."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.tenancy.interface :as tenancy]
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.control-ledger :as control-ledger]
   [ai.miniforge.worker-model.lease-authority :as lease-authority]
   [ai.miniforge.worker-model.schema :as schema]
   [malli.core :as m])
  (:import
   [java.security SecureRandom]
   [java.time Instant]
   [java.util Base64]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} audience :worker/codex-model)

(defn ^{:stratum 0} lease-for [{:worker/keys [tenant-id run-id task-id environment-uid lease-generation]}]
  {:lease/tenant-id tenant-id :lease/run-id run-id :lease/task-id task-id
   :lease/environment-uid environment-uid :lease/generation lease-generation})

(defn- ^{:stratum 0} credential-key [token]
  (when (and (string? token) (re-matches #"[A-Za-z0-9_-]{43}" token))
    [::bearer (hash/content-hash token)]))

(defn- ^{:stratum 0} lock-id [id]
  (effect/attempt-id [:worker-model/bearer id] 0))

(defn- ^{:stratum 0} secret []
  (let [bytes (byte-array 32)]
    (.nextBytes (SecureRandom.) bytes)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) bytes)))

(defn ^{:stratum 0} denied []
  (binding/refused :unauthorized :anomalies.worker-model/model-refused))

(defn ^{:stratum 0} lease-result [result]
  (cond
    (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype result))
    (binding/refused :unavailable :anomalies.worker-model/authority-unavailable)
    (and (= :conflict (:anomaly/type result))
         (= "anomalies.agent-environment" (some-> result anomaly/subtype namespace)))
    (binding/refused :unauthorized :anomalies.worker-model/model-refused)
    :else result))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Credential
  [:map {:closed true}
   [:model/audience [:= audience]]
   [:model/acting tenancy/ActingContext]
   [:model/binding worker/Binding]
   [:model/profile schema/profile]
   [:credential/expires-at [:fn #(instance? Instant %)]]
   [:credential/placement-id {:optional true} [:re #"[0-9a-f]{64}"]]])

(defn ^{:stratum 1} bearer-lock-id [token]
  (some-> token credential-key second lock-id))

(defn ^{:stratum 1} current-lease
  [controller acting worker-binding]
  (anomaly/let-ok [current (lease-result (env/active-lease controller acting (lease-for worker-binding)))]
    (when current
      {:model/lease (:environment/lease current)
       :model/expires-at (:environment/expires-at current)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} identify
  [{:keys [authority-ledger clock]} token]
  (when-let [k (credential-key token)]
    (anomaly/let-ok [entry (ledger/read-entry authority-ledger k)]
      (let [record (:ledger/entry entry)
            now (clock)]
        (when (and (m/validate Credential record)
                   (.isAfter ^Instant (:credential/expires-at record) ^Instant now))
          record)))))

(defn ^{:stratum 2} revoke!
  "Fence one credential by its retained ID. A subsequent read refuses the tombstone."
  [{:keys [authority-ledger authority-store]} id]
  (when (and (string? id) (re-matches #"[0-9a-f]{64}" id))
    (let [k [::bearer id]]
      (grant/with-model-admission! authority-store [(lock-id id)]
        (fn [_]
          (let [result (ledger/read-entry authority-ledger k)
                tombstone {::revoked true}]
            (cond
              (anomaly/anomaly? result)
              (or (control-ledger/resume-pending! authority-ledger k tombstone)
                  (control-ledger/replace-pending-create! authority-ledger k tombstone)
                  (control-ledger/replace-pending-update! authority-ledger k tombstone) result)
              (m/validate Credential (:ledger/entry result))
              (ledger/write-entry! authority-ledger k (:ledger/revision result) tombstone)
              :else true)))))))

(defn ^{:stratum 2} renew!
  "Extend a still-live bearer by digest under the same admission lock as
   revocation and model dispatch. Never resurrect an expired or revoked bearer."
  [{:keys [authority-ledger authority-store clock credential-ttl-seconds placement-lock-id] :as options} id grant-id authorize!]
  (if (and (string? id) (re-matches #"[0-9a-f]{64}" id))
    (grant/with-model-admission! authority-store (cond-> [(lock-id id) grant-id] placement-lock-id (conj placement-lock-id))
      (fn [current?]
        (let [key [::bearer id]]
          (anomaly/let-ok [{:ledger/keys [entry revision]} (ledger/read-entry authority-ledger key)]
            (if (and (m/validate Credential entry) (.isAfter ^Instant (:credential/expires-at entry) ^Instant (clock)))
              (anomaly/let-ok [allowed (authorize! entry)
                               environment (when allowed (lease-authority/environment-for options entry))
                               lease (when environment (current-lease environment (:model/acting entry) (:model/binding entry)))]
                (let [now (clock)]
                  (if (and allowed (binding/live? entry lease now) (current?)
                           (.isAfter ^Instant (:credential/expires-at entry) ^Instant now))
                    (let [expiry (first (sort [(.plusSeconds ^Instant now credential-ttl-seconds)
                                               (:model/expires-at lease) (:grant/expires-at allowed)]))]
                      (if (.isAfter ^Instant expiry ^Instant now)
                        (anomaly/let-ok [_ (ledger/write-entry! authority-ledger key revision (assoc entry :credential/expires-at expiry))]
                          {:credential/id id :credential/expires-at expiry})
                        (denied)))
                    (denied))))
              (denied))))))
    (denied)))

(defn ^{:stratum 2} issue!
  ([options acting binding profile] (issue! options acting binding profile (constantly true)))
  ([{:keys [authority-ledger authority-store environment clock credential-ttl-seconds placement-id placement-lock-id]} acting worker-binding profile reserve!]
   (let [auth (cond-> {:model/audience audience :model/acting acting :model/binding worker-binding
                       :model/profile profile}
                placement-id (assoc :credential/placement-id placement-id))
         now (clock)
         requested (.plusSeconds ^Instant now credential-ttl-seconds)]
     (if-not (and (= :native-codex-responses (:model/profile profile))
                  (m/validate Credential (assoc auth :credential/expires-at requested)))
       (denied)
       (anomaly/let-ok [lease (current-lease environment acting worker-binding)]
         (if (binding/live? auth lease (clock))
           (let [limit (:model/expires-at lease)
                 expiry (if (.isAfter requested ^Instant limit) limit requested)
                 token (secret)
                 k (credential-key token)]
             (if (.isAfter ^Instant expiry ^Instant (clock))
               (let [id (second k)
                     result (grant/with-model-admission! authority-store (cond-> [(lock-id id)] placement-lock-id (conj placement-lock-id))
                              (fn [current?]
                                (anomaly/let-ok [reserved (reserve! id)]
                                  (if (and reserved (current?))
                                    (ledger/write-entry! authority-ledger k nil (assoc auth :credential/expires-at expiry))
                                    (denied)))))]
                 (if (anomaly/anomaly? result)
                   (assoc-in result [:anomaly/data :credential/id] id)
                   {:credential/id id :credential/token token :credential/expires-at expiry}))
               (denied)))
           (denied)))))))

(comment ::model-workload-credentials)
