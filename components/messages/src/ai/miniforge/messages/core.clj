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
(ns ai.miniforge.messages.core
  "Shared message catalog loader.

   Provides a single implementation of EDN-based message loading
   with placeholder substitution. All components delegate here
   instead of maintaining their own copy."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} load-catalog
  "Load a message catalog from an EDN resource on the classpath.

   Arguments:
     resource-path - Classpath-relative path (e.g. \"config/workflow/messages/en-US.edn\")
     section-key   - Key to extract from the EDN root map (e.g. :workflow/messages)

   Returns: A delay wrapping the message map."
  [resource-path section-key]
  (delay
    (when-let [res (io/resource resource-path)]
      (get (edn/read-string (slurp res)) section-key {}))))

(defonce ^{:stratum 0} ^:private warned-keys
  ;; One warning per missing key per process: enough to be seen, not a flood.
  (atom #{}))

(defn ^{:stratum 0} all
  "Return the full message map from a catalog delay.

   Useful for bulk export — e.g. hydrating a browser-side translator
   with the same catalog the server uses."
  [catalog]
  (or @catalog {}))

;; One pass over the template, as i18n.js does in the browser. Replacing one
;; param at a time would also rewrite a token that an earlier value brought
;; in, such as a PR title holding "{number}".
(defn- ^{:stratum 0} substitute
  "Replace each {name} token in `template` with the value of the param of
   that name. A value that holds a token stays as written, a token with no
   param stays as written, and a nil value becomes \"\", as (str nil) does."
  [template params]
  (let [by-name (into {} (map (fn [[k v]] [(name k) v])) params)]
    (str/replace template #"\{([^{}]+)\}"
                 (fn [[token param-name]]
                   (if (contains? by-name param-name)
                     (str (get by-name param-name))
                     token)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} warn-missing-key!
  "A key with no catalog entry renders as its bare name -- which reads as
   a word, not an error, and once shipped an implementer a denial that
   said \"stale\" instead of naming the stale file. Say it on stderr."
  [k]
  (let [[before _] (swap-vals! warned-keys conj k)]
    (when-not (contains? before k)
      (binding [*out* *err*]
        (println (str "WARN messages: no catalog entry for " k
                      " -- rendering the key name; check the catalog resource is on the classpath"))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} t
  "Look up a message by key, substituting params into {placeholder} tokens.

   Arguments:
     catalog - A delay (from load-catalog) containing the message map
     k       - Message key
     params  - Optional map of placeholder replacements

   Returns: The resolved message string, or the key name as fallback
   (warned once per key on stderr: a bare key name is a defect, not a
   message)."
  ([catalog k] (t catalog k {}))
  ([catalog k params]
   (let [template (get @catalog k ::missing)
         template (if (= ::missing template)
                    (do (warn-missing-key! k) (name k))
                    template)]
     (if (string? template)
       (substitute template params)
       template))))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} create-translator
  "Create a translator function for a specific component's message catalog.

   Arguments:
     resource-path - Classpath-relative path to the EDN file
     section-key   - Key to extract from the EDN root map

   Returns: A function (fn t [k] ...) / (fn t [k params] ...) that
            looks up messages from the loaded catalog."
  [resource-path section-key]
  (let [catalog (load-catalog resource-path section-key)]
    (fn
      ([k] (t catalog k {}))
      ([k params] (t catalog k params)))))
