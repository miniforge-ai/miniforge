;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow-identity.recovery
  "Verify checkpoint lineage without inferring authorization from a signature."
  (:require [ai.miniforge.workflow-identity.schema :as schema]
            [ai.miniforge.workflow-identity.seal :as seal]
            [clojure.set :as set]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} authorization-fields
  {:authorization/id schema/text? :checkpoint/digest schema/digest?})

(defn- ^{:stratum 0} baseline [claims]
  ;; Unknown future constraints must not silently fall out of this comparison.
  (dissoc claims :workflow/id :identity/recovery-of :execution/allowed-runtime-classes))

(defn- ^{:stratum 0} attested [{:keys [controller subject]} identity]
  (seal/verified-claims controller subject identity))

(defn- ^{:stratum 0} lineage [source authorization]
  (merge (select-keys (:subject source) [:workflow/id :workflow/identity-digest]) authorization))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} preserves-constraints? [old fresh]
  (and (= :governed (:execution/mode fresh))
       (= (baseline old) (baseline fresh))
       (set/subset? (:execution/allowed-runtime-classes fresh) (:execution/allowed-runtime-classes old))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verified-claims [{:keys [source destination authorization]} old-envelope fresh-envelope]
  (let [authorized-shape? (schema/closed? authorization-fields authorization)
        old (when authorized-shape? (attested source old-envelope))
        fresh (when old (attested destination fresh-envelope))]
    (when (and fresh
               (not= (:workflow/id old) (:workflow/id fresh))
               (= (lineage source authorization) (:identity/recovery-of fresh))
               (preserves-constraints? old fresh))
      fresh)))

(comment (verified-claims nil nil nil))
