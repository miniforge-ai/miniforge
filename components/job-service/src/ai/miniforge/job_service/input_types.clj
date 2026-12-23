;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.input-types
  "Primitive Malli declarations whose validators use JSON value semantics."
  (:require [malli.core :as m])
  (:import
   [java.math BigDecimal]
   [java.util.regex Pattern]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} json-integer? [value]
  (or (integer? value)
      (and (instance? BigDecimal value)
           (not (pos? (.scale (.stripTrailingZeros ^BigDecimal value)))))))

(defn- ^{:stratum 0} text-length [^String value]
  (.codePointCount value 0 (.length value)))

(def ^{:stratum 0} schema-properties
  {:map #{:closed}
   :string #{:min :max}
   :int #{:min :max}
   :double #{:min :max}
   :vector #{:min :max}})

(defn ^{:stratum 0} portable-pattern? [pattern]
  (let [^Pattern compiled (re-pattern pattern)
        text (.pattern compiled)]
    (and (zero? (.flags compiled))
         (re-matches #"\^(?:(?:[A-Za-z0-9 _-]|\[[A-Za-z0-9 _-]+\])(?:[+*?]|\{[0-9]+(?:,[0-9]*)?\})?)+\$" text)
         (<= (count (re-seq #"[*+?{]" text)) 1))))

(defn- ^{:stratum 0} regex-validator [_ children _]
  (let [pattern (re-pattern (first children))]
    {:pred (fn [value] (and (string? value) (boolean (re-matches pattern value))))}))

(defn ^{:stratum 0} valid-bounds? [type {:keys [min max] :as props}]
  (let [bound? (case type
                 (:string :vector) #(and (int? %) (not (neg? %)))
                 (:int :double) number?
                 any?)]
    (and (every? bound? (vals (select-keys props [:min :max])))
         (or (nil? min) (nil? max) (<= min max)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} registry
  (merge (select-keys (m/default-schemas) [:map :vector :tuple :boolean :enum])
         {:re (m/-simple-schema {:type :re :min 1 :max 1 :compile regex-validator})
          :int (m/-simple-schema {:type :int :pred json-integer? :property-pred (m/-min-max-pred bigdec)})
          :double (m/-simple-schema {:type :double :pred number? :property-pred (m/-min-max-pred bigdec)})
          :string (m/-simple-schema {:type :string :pred string? :property-pred (m/-min-max-pred text-length)})}))

(comment
  (m/validate :int 2.0M {:registry registry}))
