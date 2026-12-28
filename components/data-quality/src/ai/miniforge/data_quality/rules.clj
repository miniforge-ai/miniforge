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
(ns ai.miniforge.data-quality.rules
  "Built-in rule constructors for data quality checks."
  (:require [ai.miniforge.data-quality.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} required-rule
  "Create a rule that checks field presence and non-nil value."
  [field & {:keys [severity] :or {severity :error}}]
  {:rule/id       (keyword (str "required-" (name field)))
   :rule/type     :required
   :rule/field    field
   :rule/severity severity
   :rule/check-fn (fn [record]
                    (let [v (get record field)]
                      (if (and (some? v) (not (and (string? v) (empty? v))))
                        {:valid? true}
                        {:valid? false
                         :message (msg/t :violation/required {:field (name field)})})))})

(def ^{:stratum 0} type-predicates
  "The value types type-check-rule checks, and the predicate for each. A
   type not listed here is not checked: its rule passes every value."
  {:string  string?
   :int     int?
   :long    int?        ;; int? covers both int and long in Clojure
   :decimal decimal?
   :double  float?      ;; float? covers both Double and Float
   :boolean boolean?
   :uuid    uuid?})

(defn ^{:stratum 0} range-rule
  "Create a rule that checks numeric bounds: min <= value <= max."
  [field min-val max-val & {:keys [severity] :or {severity :error}}]
  {:rule/id       (keyword (str "range-" (name field)))
   :rule/type     :range
   :rule/field    field
   :rule/severity severity
   :rule/check-fn (fn [record]
                    (let [v (get record field)]
                      (if (or (nil? v)
                              (and (number? v) (<= min-val v max-val)))
                        {:valid? true}
                        {:valid? false
                         :message (msg/t :violation/range
                                         {:field (name field)
                                          :value v
                                          :min min-val
                                          :max max-val})})))})

(defn ^{:stratum 0} pattern-rule
  "Create a rule that checks a string field against a regex pattern."
  [field pattern & {:keys [severity] :or {severity :warning}}]
  {:rule/id       (keyword (str "pattern-" (name field)))
   :rule/type     :pattern
   :rule/field    field
   :rule/severity severity
   :rule/check-fn (fn [record]
                    (let [v (get record field)]
                      (if (or (nil? v)
                              (and (string? v) (re-matches pattern v)))
                        {:valid? true}
                        {:valid? false
                         :message (msg/t :violation/pattern
                                         {:field (name field)
                                          :value v
                                          :pattern (str pattern)})})))})

(defn ^{:stratum 0} custom-rule
  "Create a rule with an arbitrary check function.
   check-fn: (fn [record] {:valid? bool :message str})"
  [rule-id check-fn & {:keys [severity] :or {severity :error}}]
  {:rule/id       rule-id
   :rule/type     :custom
   :rule/severity severity
   :rule/check-fn check-fn})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} type-check-rule
  "Create a rule that checks a field's value type."
  [field expected-type & {:keys [severity] :or {severity :error}}]
  (let [type-pred (get type-predicates expected-type (constantly true))]
    {:rule/id       (keyword (str "type-" (name field) "-" (name expected-type)))
     :rule/type     :type-check
     :rule/field    field
     :rule/severity severity
     :rule/check-fn (fn [record]
                      (let [v (get record field)]
                        (if (or (nil? v) (type-pred v))
                          {:valid? true}
                          {:valid? false
                           :message (msg/t :violation/type-check
                                           {:field (name field)
                                            :expected expected-type
                                            :actual (type v)})})))}))

(comment
  ((:rule/check-fn (type-check-rule :age :double)) {:age 1.5}))
