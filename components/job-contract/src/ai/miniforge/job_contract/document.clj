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
(ns ai.miniforge.job-contract.document
  "A /v1 body's JSON Schema document, generated from its Malli schema and
   spelled as the wire spells it. JSON Schema cannot state the rules a
   schema checks with a function, such as which payload fields a control
   kind takes or that a number is finite; the service checks those, and
   a document leaves them open."
  (:require
   [ai.miniforge.job-contract.spelling :as spelling]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.walk :as walk]
   [malli.json-schema :as json-schema])
  (:import
   [java.util.regex Pattern]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} dialect
  "The JSON Schema dialect of a document. Malli writes shared definitions
   under `definitions`, as draft-07 does."
  "http://json-schema.org/draft-07/schema#")

(defn- ^{:stratum 0} ecma-pattern
  "`re` in the regular expression dialect JSON Schema uses (ECMA-262). The
   contract anchors its patterns with `\\A` and `\\z`, which that dialect
   lacks; without the multiline flag its `^` and `$` mean the same."
  [^Pattern re]
  (let [text (str re)
        text (if (str/starts-with? text "\\A") (str "^" (subs text 2)) text)]
    (if (str/ends-with? text "\\z") (str (subs text 0 (- (count text) 2)) "$") text)))

(defn- ^{:stratum 0} wire-value
  [value]
  (if (keyword? value) (spelling/->snake value) value))

(defn- ^{:stratum 0} key-text
  [k]
  (if (keyword? k) (subs (str k) 1) k))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} wire-node
  "A node of a generated document as the wire spells it: property names,
   required names and enum values in snake_case, patterns in ECMA-262."
  [node]
  (cond
    (instance? Pattern node) (ecma-pattern node)
    (map? node) (cond-> node
                  (:properties node) (update :properties update-keys spelling/->snake)
                  (:required node) (update :required (partial mapv spelling/->snake))
                  (:enum node) (update :enum (partial mapv wire-value)))
    :else node))

(defn- ^{:stratum 1} canonical
  "`node` with string keys, every map's keys sorted, so a document's text
   and digest change only when the document does."
  [node]
  (if (map? node) (into (sorted-map) (update-keys node key-text)) node))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} document
  "The JSON Schema document of `body-schema`, as canonical JSON text."
  [body-schema]
  (let [generated (assoc (json-schema/transform body-schema) :$schema dialect)]
    (json/generate-string (walk/postwalk canonical (walk/postwalk wire-node generated)))))

(comment
  (ecma-pattern #"\A[0-9a-f]{64}\z")
  (document [:map {:closed true} [:run-id :uuid]]))
