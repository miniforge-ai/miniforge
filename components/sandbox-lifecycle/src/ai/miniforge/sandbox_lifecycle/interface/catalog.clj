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
(ns ai.miniforge.sandbox-lifecycle.interface.catalog
  "API surface class 2. Bounded local definition summaries."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} page-size 32)

(defn- ^{:stratum 0} identity-of [item]
  [(get-in item ["project" "id"]) (get item "id") (get item "version")])

(def ^{:private true :stratum 0} valid?
  (let [ref [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]
        label [:and [:string {:max 256}] [:fn #(not (str/blank? %))] [:re #"\A[^\p{C}\p{Zl}\p{Zp}]+\z"]]
        id [:and label [:re #"\A[A-Za-z0-9_-][A-Za-z0-9_.-]*/[A-Za-z0-9_-][A-Za-z0-9_.-]*\z"]]
        data [:or [:map {:closed true} ["kind" [:enum "empty" "static"]]]
              [:map {:closed true} ["kind" [:= "synthetic"]] ["profile" id]
               ["seed" [:int {:min -9007199254740991 :max 9007199254740991}]]]]
        item [:map {:closed true} ["id" id] ["version" label]
              ["project" [:map {:closed true} ["id" ref] ["name" label]]]
              ["isolation" [:enum "shared-kernel" "dedicated-kernel"]]
              ["lifetimeSeconds" [:int {:min 1 :max 9007199254740991}]]
              ["data" data] ["description" {:optional true} label]]]
    (m/validator [:map {:closed true} ["definitions" [:vector item]]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  "Check the complete local page before returning any summary."
  [value]
  (try+
    (when (and (map? value) (vector? (get value "definitions"))
               (<= (count (get value "definitions")) page-size) (valid? value))
      (let [items (get value "definitions")]
        (when (= (count items) (count (into #{} (map identity-of) items))) value)))
    (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} decode [limit data]
  (try+
    (when (and (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
      ;; Envelope and list, then summary, project and data per entry.
      (checked (document/read-object data (+ 2 (* 3 page-size)))))
    (catch Exception _ nil)))

(comment (checked {"definitions" []}))
