;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.retained-apply-verification
  "Check retained verification evidence, not permission to apply or roll back."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.retained-verification-reference :as reference]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.exception-policy :as exception-policy]
            [ai.miniforge.phase-opsv.retained-preparation-schema :as schema]
            [ai.miniforge.phase-opsv.verification-artifact-reference :as artifacts]
            [ai.miniforge.phase-opsv.verification-lineage :as lineage]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} admit-scope [ctx intent]
  (let [scope (:opsv/policy-apply intent)]
    (if (and (m/validate schema/Context ctx)
             (grant/valid-policy-apply-proposal? :effect/policy-apply (:effect/id intent) intent)
             (= (:workflow-run/id intent) (:execution/id ctx))
             (= (get-in ctx [:execution/input :opsv/evidence-bundle-id])
                (:opsv/evidence-bundle-id scope)))
      scope
      (reference/refused :invalid-input))))

(defn- ^{:stratum 0} current-assembly [ctx scope]
  (let [assembly (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx)
                                             (:opsv/evidence-bundle-id scope))]
    (if (m/validate schema/Assembly assembly) assembly (reference/refused :unavailable))))

(defn- ^{:stratum 0} candidate-report [candidate-hash record]
  (let [content (:artifact/content record)]
    (if (and (= :opsv-verification-report (:artifact/type record))
             (= candidate-hash (:candidate/hash content)))
      content
      (reference/refused :conflict))))

(defn- ^{:stratum 0} load-records! [ctx assembly content]
  (reduce-kv (fn [records field kind]
               (let [record (reference/read! ctx assembly kind (get content field))]
                 (if (anomaly/anomaly? record) (reduced record) (conj records record))))
             []
             (cond-> artifacts/kinds
               (not (contains? content :verification/environment)) (dissoc :verification/environment))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} load-lineage! [ctx assembly {:keys [opsv/policy-hash verification/report]
                                                  candidate-hash :candidate/hash}]
  (anomaly/let-ok [record (reference/read! ctx assembly :verification-lineage report)
                   content (candidate-report candidate-hash record)
                   records (load-records! ctx assembly content)]
    (if (= content (lineage/successful-content policy-hash records))
      report
      (reference/refused :conflict))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read! [ctx intent]
  (try+
    (reference/check-interruption!)
    (anomaly/let-ok [_bounded (reporting/admit intent)
                     scope (admit-scope ctx intent)
                     assembly (current-assembly ctx scope)]
      (load-lineage! ctx assembly scope))
    (catch InterruptedException interrupted
      (.interrupt (Thread/currentThread))
      (throw interrupted))
    (catch exception-policy/nonfatal? _ (reference/refused :unavailable))))

(comment (read! {} {}))
