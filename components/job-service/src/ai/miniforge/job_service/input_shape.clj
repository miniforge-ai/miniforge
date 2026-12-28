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
(ns ai.miniforge.job-service.input-shape
  "Compile only input declarations with a corresponding JSON discovery schema."
  (:require
   [ai.miniforge.job-service.input-types :as types]
   [clojure.walk :as walk]
   [malli.core :as m]
   [malli.json-schema :as json-schema])
  (:import [java.util.regex Pattern]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} descriptor-node [node]
  (cond
    (instance? Pattern node) (.pattern ^Pattern node)
    (map? node) (update-keys (cond-> node
                               (vector? (:items node)) (assoc :minItems (count (:items node))))
                             #(if (keyword? %) (name %) %))
    :else node))

(defn- ^{:stratum 0} json-node? [schema]
  (let [type (m/type schema)
        props (m/properties schema)
        children (m/children schema)]
    (and (contains? types/registry type)
         (every? (get types/schema-properties type #{}) (keys props))
         (types/valid-bounds? type props)
         (case type
           :map (and (or (nil? (:closed props)) (boolean? (:closed props)))
                     (every? (fn [[key entry]] (and (string? key) (every? #{:optional} (keys entry))
                                                    (or (nil? (:optional entry)) (boolean? (:optional entry)))))
                             children))
           :tuple (boolean (seq children))
           :enum (and (every? string? children) (apply distinct? children))
           :re (types/portable-pattern? (first children))
           true))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} descriptor-document [schema]
  (walk/postwalk descriptor-node
                 (assoc (json-schema/transform schema) :$schema "http://json-schema.org/draft-07/schema#")))

(defn- ^{:stratum 1} object-schema? [schema]
  (let [supported? (volatile! true)]
    (m/walk schema (fn [node _ _ _]
                     (when-not (json-node? node) (vreset! supported? false))
                     node))
    (and (= :map (m/type schema)) @supported?)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} compile-declaration [shape]
  (let [compiled? (volatile! false)]
    (walk/prewalk (fn [node] (when (m/schema? node) (vreset! compiled? true)) node) shape)
    (when-not @compiled?
      (let [schema (m/schema shape {:registry types/registry})]
        (when (object-schema? schema)
          {:validate (m/validator schema)
           :document (descriptor-document schema)})))))

(comment
  (compile-declaration [:map ["task" :string]]))
