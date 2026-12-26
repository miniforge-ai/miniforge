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
(ns ai.miniforge.sandbox-data.dataset
  "Validate the single-order scenario before joining stored rows."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-data.orders :as orders]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.charset CharacterCodingException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-data/messages/system.edn" :sandbox-data/messages))

(defn ^{:stratum 0} normalize [value]
  (if (and (map? value) (sorted? value)) (into {} value) value))

(def ^{:stratum 0} valid-plan?
  (m/validator [:map [:data :map] [:pins :map]]))

(def ^{:stratum 0} valid-scope?
  (m/validator [:and [:fn (complement record?)]
                [:map {:closed true} [:tenant :uuid] [:environment :uuid]
                 [:fingerprint [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]]))

(def ^{:private true :stratum 0} valid-rows?
  (m/validator
   [:map {:closed true}
    [:customers [:vector {:max 1} [:map {:closed true} [:id :int] [:name :string]]]]
    [:orders [:vector {:max 1} [:map {:closed true} [:id :int] [:customer :int] [:due :string] [:paid :boolean]]]]]))

(defn ^{:stratum 0} fingerprint [rows]
  (try+
    (orders/digest (signing/canonical-bytes rows))
    (catch CharacterCodingException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} unavailable []
  (anomaly/anomaly :conflict (translate :unavailable) {}))

(defn- ^{:stratum 1} normalize-items [items]
  (when (and (vector? items) (<= (count items) 1))
    (mapv normalize items)))

(defn- ^{:stratum 1} matches? [scope rows]
  ;; Payment is the only mutable fact. All IDs and relationships remain pinned.
  (and (valid-rows? rows)
       (not-any? record? [rows (first (:orders rows)) (first (:customers rows))])
       (= (:fingerprint scope)
          (fingerprint (update rows :orders (fn [items] (mapv #(assoc % :paid false) items)))))))

(defn ^{:stratum 1} invalid [reason]
  (anomaly/anomaly :invalid-input (translate reason) {}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stored-rows [scope value]
  (let [entry (normalize value)
        rows (:rows entry)]
    (when (and (map? entry) (not (record? entry)) (= #{:scope :rows} (set (keys entry)))
               (= scope (normalize (:scope entry))) (map? rows))
      (let [view (-> (normalize rows) (update :customers normalize-items) (update :orders normalize-items))]
        (when (matches? scope view) view)))))

(defn ^{:stratum 2} baseline [plan]
  (if-let [rows (orders/rows (orders/catalog) (update plan :data normalize))]
    {:rows rows :fingerprint (fingerprint rows)}
    (invalid :recipe)))
