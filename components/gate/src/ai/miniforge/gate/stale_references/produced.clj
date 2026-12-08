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
(ns ai.miniforge.gate.stale-references.produced
  "The keywords a Clojure file produces: those it writes as data (in a map
   literal, as an `assoc` or `update` argument, in a `def`'s value, or as
   a branch's value in one of those) or takes as its API (the keys its fns
   destructure, a `defmethod` dispatch value), as against those it only
   reads or passes to a function."
  (:require [ai.miniforge.gate.stale-references.positions :as positions]
            [clojure.string :as str]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-opts
  "edamame options that read any Clojure source: every syntax, reader
   conditionals kept, aliases and tagged literals left unresolved but
   distinct (an auto-resolved keyword's namespace is `::` and its alias,
   which no written keyword's can be)."
  {:all          true
   :read-cond    :preserve
   :auto-resolve #(symbol (str "::" %))
   :readers      (fn [tag] #(tagged-literal tag %))})

(defn ^{:stratum 0} form-keywords
  "The keywords FORM produces, DATA? true when FORM is written as data:
   a keyword written, and the keys a fn form destructures."
  [data? form]
  (if (keyword? form)
    (when data? [form])
    (concat (positions/param-keywords-of form) (mapcat #(apply form-keywords %) (positions/children data? form)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-forms
  "CONTENT's forms, or nil when edamame cannot read it."
  [content]
  (try+
    (edamame/parse-string-all content read-opts)
    (catch [:type :edamame/error] _ nil)
    ;; tools.reader, which reads strings and characters, refuses a bad
    ;; escape with its own ex-info.
    (catch [:type :reader-exception] _ nil)
    ;; A regex literal that does not compile, or a number that does not parse.
    (catch IllegalArgumentException _ nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} tokens
  "Of CANDIDATES, the keywords and def'd names found in CONTENT, those
   CONTENT produces: every def'd name, and each keyword `form-keywords`
   finds. All of CANDIDATES when edamame cannot read CONTENT."
  [content candidates]
  (if-let [forms (read-forms content)]
    (let [produced (into #{} (comp (mapcat #(form-keywords false %)) (map str)) forms)]
      (into #{} (filter #(or (not (str/starts-with? % ":")) (contains? produced %))) candidates))
    candidates))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; A branch's values in a map are written; a key passed to `get` is read
  (form-keywords false '(defn f [m ok?] {:status (if ok? :pending :done) :v (get m :k)}))
  ;; => (:status :pending :done :v)

  ;; Of the candidates, the def'd name and the written key
  (tokens "(defn f [m] {:status (:k m)})" #{":status" ":k" "f"})
  ;; => #{"f" ":status"}

  ;; Unreadable content keeps every candidate
  (tokens "(defn f [m] {:status (:k m)" #{":status" ":k"})
  ;; => #{":k" ":status"}

  :leave-this-here)
