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
(ns ai.miniforge.sandbox-lifecycle.interface.inventory
  "API surface class 1. Public read-only local inventory fields."
  (:require
   [ai.miniforge.sandbox-lifecycle.timestamp :as time]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} label
  [:and [:string {:max 256}] [:fn #(not (str/blank? %))] [:re #"\A[^\p{C}\p{Zl}\p{Zp}]+\z"]])

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} summary?
  (let [instant [:and [:string {:max 30}] [:fn time/utc]]]
    (m/validator
     [:map {:closed true}
      ["environmentId" label] ["name" label] ["definition" label]
      ["project" [:map {:closed true} ["id" label] ["name" label]]]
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
             (detail? detail) (= revision (get detail "revision")))
    (let [services (get detail "services")]
      (when (= (count services) (count (into #{} (map #(get % "name")) services)))
        detail))))

(comment (summary {}))
