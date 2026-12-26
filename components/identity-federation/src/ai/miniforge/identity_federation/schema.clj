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
(ns ai.miniforge.identity-federation.schema
  "Separate trusted enrollment and observations from signed source assertions."
  (:require
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Only proof, signature and claim maps. Check size before walking keys.
(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (<= (count value) 10) (not (record? value)) (not (sorted? value)) (every? keyword? (keys value))))

(def ^{:stratum 0} Label [:and [:string {:max 2048}] [:fn (complement str/blank?)]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Source [:tuple Label Label])

(def ^{:stratum 1} Trust
  [:map {:closed true}
   [:verification-keys [:map-of {:min 1} Label [:fn #(satisfies? protocol/KeyCustody %)]]]
   [:audience Label] [:allowed [:set Label]]
   [:max-age pos-int?] [:require-current? :boolean] [:require-elevation? :boolean]])

(def ^{:stratum 1} Assertion
  [:map {:closed true}
   [:signature [:and [:fn plain?] [:map {:closed true} [:signature/key-id Label] [:signature/value Label]]]]
   [:claims [:and [:fn plain?]
             [:map {:closed true}
              [:issuer Label] [:subject Label] [:tenant :uuid] [:audience Label]
              [:revision pos-int?] [:issued nat-int?] [:expires pos-int?] [:elevated-until {:optional true} pos-int?]
              [:groups [:set {:max 1024} Label]] [:complete? [:= true]]]]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Input
  [:tuple :uuid
   [:map {:closed true}
    [:profile [:= :isolated-qualification]] [:identity :map] [:person :uuid]
    [:mapping-revision pos-int?] [:sources [:map-of {:min 1} Source Trust]]]
   [:map {:closed true}
    [:now nat-int?] [:revision pos-int?]
    [:sources [:map-of Source [:map {:closed true} [:watermark pos-int?] [:confirmed-at nat-int?]
                                   [:assertion-sha256 [:and :string [:re #"\A[0-9a-f]{64}\z"]]]
                                   [:confirmed-for {:optional true} :uuid]]]]]
   [:vector {:min 1} [:and [:fn plain?] Assertion]]])
