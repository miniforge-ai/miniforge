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
(ns ai.miniforge.sandbox-data.seeding
  "Persist one seed claim in the protected per-environment reference ledger."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.readiness :as readiness]
   [ai.miniforge.sandbox-data.storage :as storage]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} seed-key [:example/initial-delivery])

(def ^{:stratum 0} ticket?
  (let [digest [:and :string [:re #"\A[a-f0-9]{64}\z"]]]
    (m/validator
     [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
      [:map {:closed true}
       [:tenant :uuid] [:environment :uuid] [:generation [:and :int [:= 1]]]
       [:uid [:and [:string {:max 256}] [:re #"\A[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)?\z"]]]
       [:target :uuid] [:run :uuid] [:operation :uuid] [:attempt :uuid] [:correlation :uuid]
       [:principal :uuid] [:session :uuid] [:intent-digest digest] [:plan-digest digest]]])))

(defn- ^{:stratum 0} permitted? [{:keys [ticket action authorized?]}]
  (and (not (.isInterrupted (Thread/currentThread)))
       (true? (authorized? action ticket))
       (not (.isInterrupted (Thread/currentThread)))))

(defn ^{:stratum 0} prepare [{:keys [ledger expected authorized?]} ticket plan action]
  (let [db (ledger/pin-store ledger expected)]
    (when (and (fn? authorized?) (ledger/durable? db) (satisfies? store/ConfirmEntry db)
               (satisfies? store/ReplaceEntry db) (= (:plan-digest ticket) (dataset/fingerprint plan)))
      (let [baseline (dataset/baseline (update plan :pins dataset/normalize))
            fingerprint (:fingerprint baseline)
            scope (assoc (select-keys ticket [:tenant :environment]) :fingerprint fingerprint)]
        (when (dataset/valid-scope? scope)
          {:db db :scope scope :ticket ticket :baseline baseline :authorized? authorized? :action action
           :claim {:ledger/revision 1
                   :ledger/entry {:action :seed :expected-revision 0 :ticket ticket :fingerprint fingerprint}}})))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} original? [{:keys [db ticket scope]}]
  (let [seed (store/read-entry db seed-key)
        original (some-> seed :ledger/entry :ticket dataset/normalize)
        binding [:tenant :environment :generation :uid :target :run :plan-digest]]
    (and (ticket? original)
         (not= (:operation ticket) (:operation original))
         (= (select-keys original binding) (select-keys ticket binding))
         (= {:ledger/revision 1
             :ledger/entry {:action :seed :expected-revision 0 :ticket original :fingerprint (:fingerprint scope)}}
            seed)
         (= seed (store/confirm-entry! db seed-key seed)))))

(defn- ^{:stratum 1} confirmed? [{:keys [db claim] :as job}]
  (and (= claim (store/read-entry db seed-key))
       (= claim (store/confirm-entry! db seed-key claim)) (permitted? job)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} deliver! [{:keys [db scope baseline claim] :as job} submit!]
  (if (and (permitted? job)
           (= {:ledger/revision 1} (store/write-entry! db seed-key nil (:ledger/entry claim)))
           (confirmed? job)
           (= 1 (:ledger/revision (storage/seed! db scope baseline)))
           (storage/at-baseline? db scope 1 (:rows baseline))
           (confirmed? job)
           (= {:revision 1} (submit! (assoc (:rows baseline) :fingerprint (:fingerprint scope))))
           (storage/at-baseline? db scope 1 (:rows baseline))
           (confirmed? job))
    {:revision 1}
    (dataset/unavailable)))

(defn ^{:stratum 2} reconcile! [{:keys [db scope baseline] :as job} read!]
  (if (and (permitted? job) (confirmed? job))
    (let [fresh! (fn [challenge] (when (confirmed? job) (read! challenge)))
          result (readiness/verify! db scope baseline 1 fresh!)]
      (if (and (not (anomaly/anomaly? result)) (confirmed? job))
        result
        (dataset/unavailable)))
    (dataset/unavailable)))
