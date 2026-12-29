;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.attested
  "N6 controller-only publication and historical verification of run-owned bundles."
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.evidence-bundle.attempt-history :as history]
            [ai.miniforge.evidence-bundle.attested-wire :as wire]
            [ai.miniforge.evidence-bundle.phase-provenance :as phases]
            [ai.miniforge.evidence-bundle.publication-validation :as publication]
            [ai.miniforge.workflow-identity.interface :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scope [{:keys [expected]}]
  (select-keys expected [:workflow/id :workflow/identity-digest]))

(defn- ^{:stratum 0} matches? [{:keys [bundle-id expected]} bundle]
  (and (uuid? bundle-id) (= bundle-id (:evidence-bundle/id bundle))
       (= (:workflow/id expected) (:evidence-bundle/workflow-id bundle))
       (not-any? #(contains? bundle %) [:workflow/attempt-id :authority/fence-generation
                                        :evidence/runtime-class :evidence/signature])))

(defn- ^{:stratum 0} verified-history [context]
  (when-let [fields (history/verified-fields context)]
    (when-let [{:keys [links latest]} (phases/verified context)]
      {:fields (cond-> fields (seq links) (assoc :evidence/phase-links links)) :latest latest})))

(defn- ^{:stratum 0} linked? [{:keys [verify-links?]} latest bundle]
  (and (fn? verify-links?) (phases/matched? latest bundle) (true? (verify-links? bundle))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verified?
  "The controller independently resolves every external link. The optional outer signature
   profile is unsupported here. Never accept content hash alone as a run binding."
  [{:keys [controller bundle-id] :as context} bundle]
  (boolean
   (and (map? bundle) (matches? context bundle)
        (:valid? (publication/validate bundle))
        (wire/reopened-with-exception-handling bundle)
        (identity/record-valid? controller (scope context) :evidence/bundle (str bundle-id) bundle)
        (when-let [{:keys [fields latest]} (verified-history context)]
          (and (= fields (select-keys bundle (keys fields))) (linked? context latest bundle))))))

(defn- ^{:stratum 1} bind-candidate [{:keys [controller bundle-id] :as context} candidate sealed-at]
  (when (and (map? candidate) (matches? context candidate))
    (when-let [{:keys [fields latest]} (verified-history context)]
      (when-let [dated (wire/prepared candidate fields sealed-at)]
        (when (and (= fields (select-keys dated (keys fields))) (linked? context latest dated))
          (identity/bind-record controller (scope context) :evidence/bundle (str bundle-id) dated))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} seal
  "Scan, redact, date, authenticate and seal a fresh publication. No upgrade of old bundles."
  [context candidate sealed-at]
  (when-let [bound (bind-candidate context candidate sealed-at)]
    (let [bundle (assoc bound :evidence/content-hash (hash/content-hash bound))]
      (when (verified? context bundle) bundle))))

(comment (verified? {} {}))
