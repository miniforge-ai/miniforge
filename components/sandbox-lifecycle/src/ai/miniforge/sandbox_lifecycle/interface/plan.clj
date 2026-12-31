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
(ns ai.miniforge.sandbox-lifecycle.interface.plan
  "API surface class 2. Check a local review against the submitted selection."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [ai.miniforge.sandbox-lifecycle.mutation :as mutation]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} service-limit 32)

(defn- ^{:stratum 0} canonical? [value]
  (try+
    (= value (str (Instant/parse value)))
    (catch java.time.DateTimeException _ false)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [label [:and [:string {:max 256}] [:fn #(not (str/blank? %))] [:re #"\A[^\p{C}\p{Zl}\p{Zp}]+\z"]]
        ref [:and :string [:re #"\A[a-zA-Z0-9_-]{1,256}\z"]]
        id [:and label [:re #"\A[^\s:/]+/[^\s:/]+\z"]]
        digest [:and :string [:re #"\A[0-9a-f]{64}\z"]]
        amount [:int {:min 1 :max 9007199254740991}]
        source [:or [:map {:closed true} ["kind" [:= "empty"]]]
                [:map {:closed true} ["kind" [:= "static"]] ["fixture" id] ["schemaVersion" label] ["sha256" digest]]
                [:map {:closed true} ["kind" [:= "synthetic"]] ["profile" id] ["schemaVersion" label]
                 ["generatorVersion" label] ["clock" [:and label [:fn canonical?]]]
                 ["seed" [:int {:min -9007199254740991 :max 9007199254740991}]]]]
        service [:map {:closed true} ["name" [:and label [:re #"\A[^\s:/]+\z"]]] ["artifact" id]]]
    (m/validator
     [:map {:closed true}
      ["planRef" ref] ["planDigest" digest] ["definition" id] ["definitionVersion" label]
      ["project" [:map {:closed true} ["id" ref] ["name" label]]] ["sourceRevision" label]
      ["services" [:vector {:min 1 :max service-limit} service]] ["data" source]
      ["isolation" [:map {:closed true} ["requested" [:enum "shared-kernel" "dedicated-kernel"]] ["available" [:= true]]]]
      ["limits" [:map {:closed true} ["cpuMillicores" amount] ["memoryMib" amount] ["storageMib" amount]]]
      ["access" [:= "private"]] ["lifetimeSeconds" amount] ["preview" :boolean]
      ["cost" [:map {:closed true} ["status" [:= "unknown"]]]] ["egress" [:enum "none" "restricted"]]])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} decode
  "Require the original key and request bytes, acceptable negotiated profile names
   and bounded response bytes. A review never grants permission to create."
  [key raw profiles limit data]
  (try+
    (when (and (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
      (let [request (mutation/decode "/v1/plans" [key] limit raw)
            args (get-in request [:body "arguments"])
            plan (document/read-object data (+ 7 service-limit))
            services (get plan "services")]
        (when (and args (valid? plan)
                   (= args (assoc (select-keys plan ["definition" "definitionVersion"])
                                  "project" (get-in plan ["project" "id"])))
                   (some #{(get-in plan ["isolation" "requested"])} profiles)
                   (= (count services) (count (into #{} (map #(get % "name")) services))))
          plan)))
    (catch Exception _ nil)))

(comment (decode "plan" nil [] 1024 nil))
