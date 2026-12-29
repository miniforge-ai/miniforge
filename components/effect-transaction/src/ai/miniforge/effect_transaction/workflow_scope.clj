;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.workflow-scope
  "The durable proposal selects the workflow commit boundary."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} owner-keys
  [:workflow/id :workflow/identity-digest :workflow/attempt-id :authority/fence-generation])

(def ^{:private true :stratum 0} operation-keys
  "An otherwise intact workflow operation cannot shed its entire owner and use legacy commit."
  #{:effect/action :effect/target :effect/payload})

(defn- ^{:stratum 0} present? [value]
  (and (string? value) (not (str/blank? value))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [owner proposal]
  (if (nil? owner)
    (and (not-any? #(contains? proposal %) owner-keys)
         (not (every? #(contains? proposal %) operation-keys)))
    (and (map? owner) (map? proposal)
         (= (set owner-keys) (set (keys owner)))
         (= owner (select-keys proposal owner-keys))
         (= (set (keys proposal)) (into operation-keys owner-keys))
         (keyword? (:effect/action proposal))
         (present? (:effect/target proposal))
         (present? (:effect/payload proposal)))))

(comment ::closed-workflow-operation)
