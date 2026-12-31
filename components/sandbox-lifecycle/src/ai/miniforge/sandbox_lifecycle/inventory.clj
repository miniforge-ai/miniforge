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
(ns ai.miniforge.sandbox-lifecycle.inventory
  "API surface class 1 for inventory fields and class 2 for first-party JSON decoding."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [ai.miniforge.sandbox-lifecycle.timestamp :as time]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} label
  [:and [:string {:max 256}] [:fn #(not (str/blank? %))] [:re #"\A[^\p{C}\p{Zl}\p{Zp}]+\z"]])

(def ^{:private true :stratum 0} summary-fields
  ["environmentId" "name" "definition" "project" "owner" "state" "access" "cleanup" "expiresAt" "observedAt"])

(defn- ^{:stratum 0} canonical-id? [s]
  (and (string? s) (when-let [id (parse-uuid s)] (= s (str id)))))

(defn- ^{:stratum 0} lease? [view]
  (let [pair (select-keys view ["leaseId" "leaseGeneration"])
        generation (get pair "leaseGeneration")
        id (get pair "leaseId")]
    (or (empty? pair)
        (and (string? id) (re-matches #"[a-zA-Z0-9_-]{1,256}" id) (pos-int? generation) (<= generation 9007199254740991)))))

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

(defn- ^{:stratum 0} unique-services? [view]
  (let [services (get view "services")]
    (= (count services) (count (into #{} (map #(get % "name")) services)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} summary?
  (let [instant [:and [:string {:max 30}] [:fn time/utc]]
        id [:and [:string {:min 36 :max 36}] [:fn canonical-id?]]]
    (m/validator
     [:map {:closed true}
      ["environmentId" id] ["name" label] ["definition" label]
      ["project" [:map {:closed true} ["id" id] ["name" label]]]
      ["owner" [:map {:closed true} ["name" label]]]
      ["state" label] ["access" label] ["cleanup" label] ["expiresAt" instant]
      ["observedAt" {:optional true} instant]])))

(def ^{:private true :stratum 1} detail?
  (let [data [:or [:map {:closed true} ["kind" [:enum "empty" "static"]]]
              [:map {:closed true} ["kind" [:= "synthetic"]] ["profile" label]
               ["seed" [:int {:min -9007199254740991 :max 9007199254740991}]]]]
        kernel [:enum "shared-kernel" "dedicated-kernel"]
        service [:map {:closed true} ["name" label] ["status" label]]]
    (m/validator
     [:map {:closed true}
      ["revision" [:int {:min 0 :max 9007199254740991}]]
      ["isolation" [:map {:closed true} ["requested" kernel] ["observed" {:optional true} kernel]]]
      ["services" [:vector {:max 32} service]] ["verification" label] ["data" data]
      ["cost" [:map {:closed true} ["status" [:= "unknown"]]]]
      ["operations" [:vector {:max 0} :any]] ["previews" [:vector {:max 0} :any]]
      ["actions" [:vector {:max 0} :any]]])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} summary [{:keys [object summary]}]
  (when (and (plain? summary) (plain? (get summary "project")) (plain? (get summary "owner"))
             (summary? summary) (= (str (:id object)) (get summary "environmentId"))
             (= (str (:project object)) (get-in summary ["project" "id"])))
    summary))

(defn ^{:stratum 2} detail [{:keys [revision detail]}]
  (when (and (plain? detail) (every? plain? (map detail ["isolation" "data" "cost"]))
             (vector? (get detail "services")) (<= (count (get detail "services")) 32)
             (every? plain? (get detail "services"))
             (detail? detail) (= revision (get detail "revision")) (unique-services? detail))
    detail))

(defn ^{:stratum 2} decode
  "Check a complete, unpaged local response against the requested target."
  [command data]
  (try+
    (let [listing (= [:list] command)
          value (document/read-object data (if listing 98 46))
          items (get value "environments")]
      (cond
        (nil? value) nil
        listing
        (when (and (= 1 (count value)) (vector? items) (<= (count items) 32)
                   (every? summary? items)
                   (= (count items) (count (into #{} (map #(get % "environmentId")) items))))
          value)
        (and (= command [:inspect (get value "environmentId")]) (lease? value)
             (summary? (select-keys value summary-fields))
             (detail? (apply dissoc value "leaseId" "leaseGeneration" summary-fields))
             (unique-services? value)) value))
    (catch Exception _ nil)))
