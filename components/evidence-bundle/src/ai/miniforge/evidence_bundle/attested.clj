;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.attested
  "N6 controller-only publication and historical verification of run-owned bundles."
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.evidence-bundle.attempt-history :as history]
            [ai.miniforge.evidence-bundle.canonical-validation :as canonical]
            [ai.miniforge.evidence-bundle.edn-codec :as codec]
            [ai.miniforge.evidence-bundle.publication-compliance :as compliance]
            [ai.miniforge.evidence-bundle.publication-validation :as publication]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scope [{:keys [expected]}]
  (select-keys expected [:workflow/id :workflow/identity-digest]))

(defn- ^{:stratum 0} matches? [{:keys [bundle-id expected]} bundle]
  (and (uuid? bundle-id) (= bundle-id (:evidence-bundle/id bundle))
       (= (:workflow/id expected) (:evidence-bundle/workflow-id bundle))
       (not-any? #(contains? bundle %) [:workflow/attempt-id :authority/fence-generation
                                         :evidence/runtime-class :evidence/signature])))

(defn- ^{:stratum 0} linked? [{:keys [verify-links?]} bundle]
  (and (fn? verify-links?) (true? (verify-links? bundle))))

(defn- ^{:stratum 0} prepared [candidate fields sealed-at]
  (when (and (inst? sealed-at)
             (not-any? #(contains? candidate %) [:record/binding :evidence/content-hash
                                                  :evidence/sealed-at :compliance/created-at])
             (not-any? #(contains? candidate %) (keys fields)))
    (let [input (merge candidate fields)]
      (when (:valid? (canonical/validate-with-exception-handling input))
        (let [dated (assoc (compliance/prepare input)
                           :evidence/sealed-at sealed-at :compliance/created-at sealed-at)
              persisted (try (codec/decode-with-exception-handling (codec/encode dated))
                             (catch IllegalArgumentException _ nil))
              normalized (walk/postwalk #(if (instance? java.util.Date %)
                                           (.toInstant ^java.util.Date %) %) dated)
              digest (artifact/content-digest normalized)
              bound-records (fn [bundle]
                              (frequencies (filter #(and (map? %) (contains? % :record/binding))
                                                   (tree-seq coll? seq bundle))))]
          ;; Normalizing an already signed nested record would destroy its authentication.
          (when (and (= normalized persisted) (string? digest)
                     (= digest (artifact/content-digest persisted))
                     (= (count (tree-seq coll? seq dated)) (count (tree-seq coll? seq normalized)))
                     (= (bound-records input) (bound-records persisted)))
            persisted))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verified?
  "The controller independently resolves every external link. The optional outer signature
   profile is unsupported here. Never accept content hash alone as a run binding."
  [{:keys [controller bundle-id] :as context} bundle]
  (boolean
   (and (map? bundle) (matches? context bundle)
        (:valid? (publication/validate bundle))
        (identity/record-valid? controller (scope context) :evidence/bundle (str bundle-id) bundle)
        (when-let [fields (history/verified-fields context)]
          (and (= fields (select-keys bundle (keys fields))) (linked? context bundle))))))

(defn- ^{:stratum 1} bind-candidate [{:keys [controller bundle-id] :as context} candidate sealed-at]
  (when (and (map? candidate) (matches? context candidate))
    (when-let [fields (history/verified-fields context)]
      (when-let [dated (prepared candidate fields sealed-at)]
        (when (and (= fields (select-keys dated (keys fields))) (linked? context dated))
          (identity/bind-record controller (scope context) :evidence/bundle (str bundle-id) dated))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} seal
  "Scan, redact, date, authenticate and seal a fresh publication. No upgrade of old bundles."
  [context candidate sealed-at]
  (when-let [bound (bind-candidate context candidate sealed-at)]
    (let [bundle (assoc bound :evidence/content-hash (hash/content-hash bound))]
      (when (verified? context bundle) bundle))))

(comment (verified? {} {}))
