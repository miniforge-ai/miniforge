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
(ns ai.miniforge.sandbox-data.storage
  "Publish a whole reference dataset as one conditional ledger write."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.dataset :as dataset]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} dataset-key
  "One dataset per environment store. A clone needs an unused store."
  [:example/orders])

(defn ^{:stratum 0} joined [{:keys [customers orders]}]
  (let [names (into {} (map (juxt :id :name)) customers)]
    (mapv (fn [{:keys [id customer due]}] {:order id :customer (names customer) :due due})
          (remove :paid orders))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} current [db scope expected]
  (anomaly/let-ok [{:ledger/keys [entry revision] :as row} (store/read-entry db dataset-key)]
    ;; Validate a normalized view, but confirm and replace the exact original row.
    (if-let [rows (when (and (pos-int? revision) (or (nil? expected) (= expected revision)))
                    (dataset/stored-rows scope entry))]
      (anomaly/let-ok [confirmed (if (satisfies? store/ConfirmEntry db)
                                   (store/confirm-entry! db dataset-key row)
                                   row)]
        (if (= confirmed row)
          {:revision revision :rows rows :confirmed row}
          (dataset/unavailable)))
      (dataset/unavailable))))

(defn- ^{:stratum 1} publish! [db scope confirmed rows]
  (let [value {:scope scope :rows rows}]
    (anomaly/let-ok [written (if confirmed
                               (store/replace-entry! db dataset-key confirmed value)
                               (store/write-entry! db dataset-key nil value))]
      (assoc written :fingerprint (dataset/fingerprint rows)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} at-baseline? [db scope revision rows]
  (let [observed (current db scope revision)]
    (and (not (anomaly/anomaly? observed)) (= revision (:revision observed)) (= rows (:rows observed)))))

(defn ^{:stratum 2} seed! [db scope baseline]
  (if (= (:fingerprint baseline) (:fingerprint scope))
    (publish! db scope nil (:rows baseline))
    (dataset/unavailable)))

(defn ^{:stratum 2} replace! [db scope baseline expected]
  (if (= (:fingerprint baseline) (:fingerprint scope))
    (anomaly/let-ok [{:keys [confirmed]} (current db scope expected)]
      (publish! db scope confirmed (:rows baseline)))
    (dataset/unavailable)))

(defn ^{:stratum 2} outstanding [db scope]
  (anomaly/let-ok [{:keys [revision rows]} (current db scope nil)]
    {:revision revision :orders (joined rows)}))

(defn ^{:stratum 2} pay! [db scope id expected]
  (anomaly/let-ok [{:keys [rows confirmed]} (current db scope expected)]
    (let [order (first (:orders rows))]
      (if (and (= id (:id order)) (false? (:paid order)))
        (publish! db scope confirmed (assoc-in rows [:orders 0 :paid] true))
        (dataset/unavailable)))))
