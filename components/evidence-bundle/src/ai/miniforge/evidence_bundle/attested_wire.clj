;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.attested-wire
  "Compare the complete portable representation before sealing and on receipt."
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.canonical-validation :as canonical]
            [ai.miniforge.evidence-bundle.edn-codec :as codec]
            [ai.miniforge.evidence-bundle.publication-compliance :as compliance]
            [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} vector-sequences?
  "After bounded validation, reject lists everywhere including composite map keys."
  [value]
  (not-any? seq? (tree-seq coll? seq value)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reopened-with-exception-handling [value]
  (when (vector-sequences? value)
    (try
      (let [persisted (codec/decode-with-exception-handling (codec/encode value))
            digest (artifact/content-digest value)]
        (when (and (= value persisted) (string? digest)
                   (= digest (artifact/content-digest persisted)))
          persisted))
      (catch IllegalArgumentException _ nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepared [candidate fields sealed-at]
  (when (and (inst? sealed-at)
             (not-any? #(contains? candidate %) [:record/binding :evidence/content-hash
                                                  :evidence/sealed-at :compliance/created-at])
             (not-any? #(contains? candidate %) (keys fields)))
    (let [input (merge candidate fields)]
      (when (and (:valid? (canonical/validate-with-exception-handling input)) (vector-sequences? input))
        (let [dated (assoc (compliance/prepare input)
                           :evidence/sealed-at sealed-at :compliance/created-at sealed-at)
              normalized (walk/postwalk #(if (instance? java.util.Date %)
                                           (.toInstant ^java.util.Date %) %) dated)
              persisted (reopened-with-exception-handling normalized)
              bound-records (fn [bundle]
                              (frequencies (filter #(and (map? %) (contains? % :record/binding))
                                                   (tree-seq coll? seq bundle))))]
          ;; Normalizing an already signed nested record would destroy its authentication.
          (when (and persisted
                     (= (count (tree-seq coll? seq dated)) (count (tree-seq coll? seq normalized)))
                     (= (bound-records input) (bound-records persisted)))
            persisted))))))

(comment ::bounded-publication)
