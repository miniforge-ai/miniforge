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
(ns ai.miniforge.pipeline-config.rule-registry
  "Atom-backed registry mapping rule type keywords to constructor functions."
  (:require [ai.miniforge.data-quality.interface :as dq]
            [ai.miniforge.pipeline-config.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} required-rule [{:rule/keys [field]}]
  (dq/required-rule field))

(defn- ^{:stratum 0} type-check-rule
  "A type-check rule for a type data-quality checks. Any other type would
   build a rule that passes every value, so it throws, and the descriptor
   stays invalid data."
  [{:rule/keys [field expected-type]}]
  (if (contains? dq/checked-types expected-type)
    (dq/type-check-rule field expected-type)
    (let [type-text  (pr-str expected-type)
          types-text (pr-str (sort dq/checked-types))
          message    (msg/system-t :rule/unchecked-type {:type  type-text
                                                         :types types-text})]
      (throw (ex-info message {:rule/expected-type expected-type})))))

(defn- ^{:stratum 0} range-rule
  "A range rule with numeric bounds, min no greater than max. Without them
   the built rule's check throws on the first numeric value, after earlier
   stages have run, so it throws here and the descriptor stays invalid
   data that preflight refuses."
  [{:rule/keys [field min max]}]
  (if (and (number? min) (number? max) (<= min max))
    (dq/range-rule field min max)
    (let [message (msg/system-t :rule/range-bounds {:min (pr-str min)
                                                    :max (pr-str max)})]
      (throw (ex-info message {:rule/min min
                               :rule/max max})))))

(defn- ^{:stratum 0} pattern-rule [{:rule/keys [field pattern]}]
  (dq/pattern-rule field (re-pattern pattern)))

(defn- ^{:stratum 0} invalid-rule
  "The descriptor, kept as data with a :rule/error and no check fn."
  [descriptor e]
  (assoc descriptor :rule/error {:error/kind    :rule/invalid-config
                                 :error/type    (.getName (class e))
                                 :error/message (ex-message e)}))

(def ^{:stratum 0} ^:private severities
  "The severities data-quality acts on: :error filters a failing record
   out, :warning keeps it."
  #{:error :warning})

(defn- ^{:stratum 0} unsupported-severity
  "The descriptor, kept as data with a :rule/error naming a declared
   severity data-quality does not act on, and no check fn."
  [{:rule/keys [severity] :as descriptor}]
  (let [message (msg/system-t :rule/unsupported-severity {:severity (pr-str severity)})]
    (assoc descriptor :rule/error {:error/kind    :rule/invalid-config
                                   :error/message message})))

(defn- ^{:stratum 0} with-declared-severity
  "The built rule with the descriptor's :rule/severity, when it declares
   one. The constructors take only their fields, so a declared :warning
   would otherwise become the constructor's default."
  [rule {:rule/keys [severity]}]
  (cond-> rule
    severity (assoc :rule/severity severity)))

(defn ^{:stratum 0} register-rule!
  "Register a custom rule by id. rule-fn is the instantiated rule."
  [registry rule-id rule-fn]
  (swap! registry assoc-in [:custom-rules rule-id] rule-fn)
  nil)

(defn ^{:stratum 0} resolve-rules
  "Convert a rule registry into a flat lookup map suitable for the resolver.
   Returns a map where:
     - built-in type keywords map to resolver fns
     - custom rule ids map to rule instances."
  [registry]
  (let [{:keys [resolvers custom-rules]} @registry]
    (merge resolvers custom-rules)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private constructors
  "Built-in rule types and the constructor for each."
  {:required   required-rule
   :type-check type-check-rule
   :range      range-rule
   :pattern    pattern-rule})

(defn- ^{:stratum 1} guarded-constructor
  "Wrap a built-in constructor. A descriptor it cannot build (a missing
   field, a pattern that does not compile, a declared severity other than
   :error or :warning) is configuration the caller got wrong, not a crash:
   return it with a :rule/error and no check fn, so preflight refuses it by
   name. Plain try: pipeline-config has no slingshot dependency (rule 211)."
  [constructor]
  (fn [{:rule/keys [severity] :as descriptor}]
    (if (and (some? severity) (not (contains? severities severity)))
      (unsupported-severity descriptor)
      (try
        (with-declared-severity (constructor descriptor) descriptor)
        (catch Exception e
          (invalid-rule descriptor e))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-rule-registry
  "Create a rule registry pre-loaded with built-in rule type resolvers.
   Built-in types: :required, :type-check, :range, :pattern. A built rule
   keeps the descriptor's :rule/severity when it declares one; a severity
   other than :error or :warning makes the descriptor invalid. A descriptor a
   built-in constructor cannot build resolves to itself with a :rule/error.
   Custom rules are registered separately by id."
  []
  (atom {:resolvers    (update-vals constructors guarded-constructor)
         :custom-rules {}}))

(comment
  (let [resolve-range (:range (resolve-rules (create-rule-registry)))]
    (resolve-range {:rule/field :age
                    :rule/min   0
                    :rule/max   120})))
