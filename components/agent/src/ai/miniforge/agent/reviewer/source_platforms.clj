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
(ns ai.miniforge.agent.reviewer.source-platforms
  "How source read with its reader conditionals kept reads on each platform
   they name, so a name, a parameter vector, a method or an `ns` alias a
   conditional holds is where that platform's reader puts it.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} features [form]
  (cond
    (reader-conditional? form) (concat (map str (take-nth 2 (:form form))) (mapcat features (:form form)))
    (tagged-literal? form)     (features (:form form))
    (coll? form)               (mapcat features form)))

(defn- ^{:stratum 0} chosen [feature conditional]
  (take 1 (for [[key value] (partition 2 (:form conditional)) :when (contains? (hash-set feature ":default") (str key))] value)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} resolved [feature form]
  (let [within #(mapcat (partial resolved feature) %)]
    (cond
      (and (reader-conditional? form) (:splicing? form)) (apply concat (filter sequential? (within (chosen feature form))))
      (reader-conditional? form)                         (within (chosen feature form))
      (tagged-literal? form)                             [(tagged-literal (:tag form) (first (within [(:form form)])))]
      (map? form)                                        [(with-meta (into {} (map vec (partition 2 (within (apply concat form))))) (meta form))]
      (seq? form)                                        [(with-meta (apply list (within form)) (meta form))]
      (coll? form)                                       [(with-meta (into (empty form) (within form)) (meta form))]
      :else                                              [form])))

(defn ^{:stratum 1} platforms
  "The platforms the reader conditionals in FORMS, read with them kept,
   name, as features such as `\":clj\"`; one nil platform, which takes only
   `:default` branches, when they name none."
  [forms]
  (or (seq (distinct (mapcat features forms))) [nil]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} platform-read
  "FORMS, read with their reader conditionals kept, as PLATFORM reads them.
   A platform reads a conditional as its own branch, else the `:default`
   one, else as nothing, and a spliced branch as the forms it holds. FORMS
   with no reader conditional read as themselves."
  [platform forms]
  (mapcat #(resolved platform %) forms))

;; Rich comment
(comment
  (platforms [(reader-conditional '(:clj (f) :cljs (g)) false) '(h)])              ; => (":clj" ":cljs")
  (platform-read ":cljs" [(reader-conditional '(:clj (f) :cljs (g)) false) '(h)])  ; => ((g) (h))
  (platform-read nil ['(h)]))  ; => ((h))
