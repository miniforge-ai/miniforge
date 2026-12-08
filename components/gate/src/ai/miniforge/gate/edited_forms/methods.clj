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
(ns ai.miniforge.gate.edited-forms.methods
  "The units of a top-level defrecord, deftype, extend-type or
   extend-protocol form: its head and each protocol, type and method after
   it, whole. A method's context is the form's head symbol, its name and the
   protocol or type it is listed under, never the fields, so a field added
   to a record leaves its methods unedited.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private method-forms
  "Head symbols of the top-level forms whose protocols, types and methods
   are units of their own, each with the number of elements before the
   first of these: the head symbol and the record, type or protocol name,
   and a defrecord's or deftype's fields."
  {'defrecord 3 'deftype 3 'extend-type 2 'extend-protocol 2})

(defn- ^{:stratum 0} element-bounds
  "ELEMENT's edamame location twice, as [from to]: it holds both ends."
  [element]
  [(:loc element) (:loc element)])

(defn- ^{:stratum 0} method?
  [element]
  (seq? (:obj element)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} listed-under
  "For each of SPECS, the last non-method element up to it; nil before
   the first."
  [specs]
  (rest (reductions (fn [label spec] (if (method? spec) label spec)) nil specs)))

(defn- ^{:stratum 1} spec-unit
  "A method's heads are OWNER (head symbol and name) and LABEL; any other
   element's are OWNER alone."
  [position owner spec label]
  (let [heads (if (and label (method? spec)) (conj owner (element-bounds label)) owner)]
    (into [position heads] (element-bounds spec))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} method-units
  "[position heads from to] for each unit of LOCATED, as
   `edited-forms/unit-bounds` gives them: its head, to the end of its name
   or fields, then each element after that. Nil unless `method-forms` names
   its head symbol and an element follows its name or fields."
  [position {:keys [obj loc]}]
  (let [prefix (when (seq? obj) (method-forms (:obj (first obj))))
        specs  (when prefix (drop prefix obj))]
    (when (seq specs)
      (let [owner    (mapv element-bounds (take 2 obj))
            head-end (:loc (nth obj (dec prefix)))]
        (cons [position [] loc head-end]
              (map (partial spec-unit position owner) specs (listed-under specs)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A record's head, protocol and method units, with each one's context
  (require '[ai.miniforge.gate.edited-forms :as edited-forms])
  (map (juxt :start :end :context)
       (edited-forms/form-spans "(defrecord R [a]\n  P\n  (m [_] a))\n" false))
  ;; => ([1 1 [nil]] [2 2 [nil "defrecord" "R"]] [3 3 [nil "defrecord" "R" "P"]])

  :leave-this-here)
