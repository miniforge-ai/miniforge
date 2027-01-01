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
(ns ai.miniforge.agent.reviewer.source-bindings
  "Whether a binding form binds a name, so a local hides only the names its
   pattern binds."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private key-lists
  "The names of the map-pattern keys whose value lists the names it binds,
   as in `{:keys [a b]}`, with or without a namespace."
  #{"keys" "syms" "strs"})

(defn ^{:stratum 0} keyword-symbol?
  "True when FORM is a keyword as `source-forms` reads one: a symbol whose
   text starts with `:`, or whose name does. The reader gives a namespaced
   map's bare keyword key, `:keys` in `#:a{:keys [x]}`, as `a/:keys`."
  [form]
  (or (str/starts-with? (str form) ":")
      (and (symbol? form) (str/starts-with? (name form) ":"))))

(defn- ^{:stratum 0} key-name [form]
  (last (str/split (str form) #"[:/]")))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} local-symbol? [form]
  (and (symbol? form) (not= '& form) (not (keyword-symbol? form))))

(defn- ^{:stratum 1} entry-patterns [[k v]]
  (let [directive (and (keyword-symbol? k) (key-name k))]
    (cond
      (not directive)                         [k]
      (and (key-lists directive) (vector? v)) (mapv (comp symbol key-name) v)
      (= "as" directive)                      [v]
      :else                                   nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} binds?
  "True when PATTERN, a binding form, binds a local named LOCAL: a symbol in
   it, or a name a map pattern's `:keys`, `:syms` or `:strs` lists or its
   `:as` names, in either branch of a reader conditional. A map pattern's
   lookup keys, a keyword and a default bind none. LOCAL is nil for a name
   no local can hide: a keyword or a qualified symbol."
  [local pattern]
  (boolean
   (cond
     (nil? local)                  false
     (reader-conditional? pattern) (some #(binds? local %) (take-nth 2 (rest (:form pattern))))
     (map? pattern)                (some #(binds? local %) (mapcat entry-patterns pattern))
     (vector? pattern)             (some #(binds? local %) pattern)
     :else                         (and (local-symbol? pattern) (= local (name pattern))))))

;; Rich comment
(comment
  (binds? "run" '[{x 'run} m])            ; => false
  (binds? "run" '[{:keys [a/run]} & more])  ; => true
  (binds? "a" '[{:or {a 1} :as all}]))  ; => false
