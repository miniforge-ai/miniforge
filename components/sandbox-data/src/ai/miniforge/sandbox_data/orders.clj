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
(ns ai.miniforge.sandbox-data.orders
  "The reference fixture has no input path for live data."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [clojure.java.io :as io]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io IOException)
   (java.security MessageDigest)
   (java.time DateTimeException Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} generator
  {:version "1.0.0" :customer 1 :customer-name "Example" :due-offset-seconds 86400 :id-source :seed})

;; Capture the shipped code and its parameters together at namespace load.
(def ^{:private true :stratum 0} implementation
  (try+
    (when-let [source (io/resource "ai/miniforge/sandbox_data/orders.clj")]
      (with-open [stream (io/input-stream source)] (.readAllBytes stream)))
    (catch IOException _ nil)))

(def ^{:private true :stratum 0} schema
  {:customers {:id :integer :name :string}
   :orders {:id :integer :customer :customers/id :due :instant :paid :boolean}})

(def ^{:private true :stratum 0} fixture
  {:customers [{:id 1 :name "Example"}]
   :orders [{:id 100 :customer 1 :due "2025-12-31T00:00:00Z" :paid false}]})

(defn ^{:stratum 0} digest [content]
  (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") content))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} entry [kind version value]
  (let [content (if (bytes? value) (aclone ^bytes value) (signing/canonical-bytes value))]
    {:content content :kind kind :version version :sha256 (digest content)}))

(defn- ^{:stratum 1} generate [{:keys [clock seed] :as data}]
  (when (and (string? clock) (int? seed) (<= -9007199254740991 seed 9007199254740991)
             (= data {:kind :synthetic :profile :example/overdue-order :generator-version (:version generator)
                      :schema-version "1" :clock clock :seed seed}))
    (try+
      (let [now (Instant/parse clock)
            {:keys [customer customer-name due-offset-seconds]} generator]
        (when (= clock (str now))
          {:customers [{:id customer :name customer-name}]
           :orders [{:id seed :customer customer :due (str (.minusSeconds now due-offset-seconds)) :paid false}]}))
      (catch DateTimeException _ nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} catalog []
  (let [profile {:generator :example/orders-generator :schema :example/orders-schema}]
    (cond-> {:example/orders-schema (entry :schema "1" schema)
             :example/orders-v1 (assoc (entry :fixture "1" fixture) :schema :example/orders-schema)}
      implementation
      (assoc :example/orders-generator (entry :generator (:version generator) implementation)
             :example/overdue-order (merge (entry :profile "1" profile) profile)))))

(defn ^{:stratum 2} rows [registry {:keys [data pins]}]
  (let [pinned? (fn [ref]
                  (when-let [artifact (get registry ref)]
                    (= (get pins ref) (select-keys artifact [:kind :version :sha256]))))]
    (cond
      (= data {:kind :empty}) {:customers [] :orders []}
      (not (pinned? :example/orders-schema)) nil
      (= data {:kind :static :fixture :example/orders-v1 :schema-version "1"
               :sha256 (get-in registry [:example/orders-v1 :sha256])})
      (when (pinned? :example/orders-v1) fixture)
      (and (pinned? :example/overdue-order) (pinned? :example/orders-generator)) (generate data))))
