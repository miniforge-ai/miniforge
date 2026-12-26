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
(ns ai.miniforge.sandbox-definition.schema
  "Closed N16 v1 data shapes."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.time Instant)
   (java.time.format DateTimeParseException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Target
   [:map {:closed true}
    [:capabilities environment/Capabilities]
    [:policy-revision pos-int?]
    [:verified-isolation [:set (into [:enum] environment/isolation-levels)]]
    [:egress [:enum :none :restricted]]
    [:service-graph? [:= true]]
    [:preview? :boolean] [:access [:= :private]]])

(defn- ^{:stratum 0} utc? [value]
  (try+
    (= value (str (Instant/parse value)))
    (catch DateTimeParseException _ false)))

(def ^{:stratum 0} Version [:and :string [:fn (complement str/blank?)]])

(def ^{:stratum 0} Quantity [:int {:min 1 :max 9007199254740991}])

(def ^{:stratum 0} Port [:int {:min 1 :max 65535}])

(def ^{:stratum 0} Names [:and [:vector simple-keyword?] [:fn #(= (count %) (count (set %)))]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Data
  [:multi {:dispatch :kind}
   [:empty [:map {:closed true} [:kind [:= :empty]]]]
   [:static [:map {:closed true}
             [:kind [:= :static]] [:fixture qualified-keyword?]
             [:schema-version Version] [:sha256 [:re #"\A[0-9a-f]{64}\z"]]]]
   [:synthetic [:map {:closed true}
                [:kind [:= :synthetic]] [:profile qualified-keyword?]
                [:generator-version Version] [:schema-version Version]
                [:seed [:int {:min -9007199254740991 :max 9007199254740991}]]
                [:clock [:and :string [:fn utc?]]]]]])

(def ^{:stratum 1} Service
  [:map {:closed true}
   [:name simple-keyword?] [:artifact qualified-keyword?]
   [:depends-on {:optional true} Names]
   [:ports {:optional true} [:and [:vector Port] [:fn #(= (count %) (count (set %)))]]]])

(def ^{:stratum 1} Readiness
  [:map {:closed true}
   [:service simple-keyword?] [:check qualified-keyword?] [:timeout-seconds Quantity]])

(def ^{:stratum 1} Preview
  [:or [:= :disabled] [:map {:closed true} [:service simple-keyword?] [:port Port]]])

(def ^{:stratum 1} Limits
  [:map {:closed true}
   [:cpu-millicores Quantity] [:memory-mib Quantity] [:storage-mib Quantity]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Definition
  [:map {:closed true}
   [:id qualified-keyword?] [:version Version] [:description {:optional true} :string]
   [:isolation [:enum :isolation/shared-kernel :isolation/dedicated-kernel]]
   [:limits Limits] [:lifetime-seconds Quantity]
   [:egress {:optional true} [:enum :none :restricted]] [:preview {:optional true} Preview]
   [:services [:vector {:min 1} Service]] [:data Data]
   [:readiness [:vector {:min 1} Readiness]]])
