;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.inputs
  "Freeze the exact values selected by the trusted admission resolver. Keep retained bytes out of claims."
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} digests
  {:workflow/definition :workflow/definition-digest
   :workflow/spec :workflow/spec-digest
   :workflow/contract :workflow/contract-digest
   :workflow/intent :workflow/intent-digest
   :execution/constraints :execution/constraints-digest
   :policy/baseline :policy/digest})

(defn ^{:stratum 0} snapshot-bytes [value]
  ;; The canonical encoder refuses malformed UTF-8 and unsupported values.
  (try (if (bytes? value) (aclone ^bytes value) (signing/canonical-bytes value))
       (catch IllegalArgumentException _ nil)
       (catch java.nio.charset.CharacterCodingException _ nil)))

(defn- ^{:stratum 0} concrete-definition? [definition]
  (and (map? definition) (keyword? (:workflow/id definition))
       (schema/resolved-version? (:workflow/version definition))))

(defn- ^{:stratum 0} verified-copy [read-snapshot claims result k field]
  (let [hash-value (get claims field)
        stored (read-snapshot k hash-value)
        copy (when (bytes? stored) (aclone ^bytes stored))]
    (if (and copy (= hash-value (seal/digest copy)))
      (assoc result k copy)
      (reduced nil))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} issuable? [claims]
  (and (schema/claims? claims)
       (not (contains? claims :identity/recovery-of))
       (some? (snapshot-bytes claims))))

(defn- ^{:stratum 1} freeze-input [result k value]
  (if-let [snapshot (snapshot-bytes value)]
    (assoc result k snapshot)
    (reduced nil)))

(defn ^{:stratum 1} hashes [snapshots]
  (into {} (map (fn [[k value]] [(get digests k) (seal/digest value)])) snapshots))

(defn ^{:stratum 1} verified-copies
  "Read and verify private copies, so a caller never needs to reopen unchecked paths."
  [{:keys [read-snapshot]} claims]
  (when (fn? read-snapshot)
    (reduce-kv (partial verified-copy read-snapshot claims) {} digests)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} freeze [inputs]
  (when (and (map? inputs) (= (set (keys digests)) (set (keys inputs)))
             (every? some? (vals inputs))
             (concrete-definition? (:workflow/definition inputs)))
    (reduce-kv freeze-input {} inputs)))

(defn ^{:stratum 2} retain!
  [{:keys [retain-snapshot!] :as controller} claims snapshots]
  (and (fn? retain-snapshot!)
       (every? (fn [[k value]]
                 (true? (retain-snapshot! k (get claims (get digests k)) value)))
               snapshots)
       (some? (verified-copies controller claims))))

(comment (freeze {}))
