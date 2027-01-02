;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.retained-apply-verification-integration-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.artifact-test-support :as storage]
            [ai.miniforge.phase-opsv.candidate-verification-fixtures :as verification]
            [ai.miniforge.phase-opsv.environment-comparison-fixtures :as environment]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.interface.apply-verification :as apply-verification]
            [ai.miniforge.phase-opsv.test-support :as support]
            [ai.miniforge.phase-opsv.retained-read-probe :as probe]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} intent [ctx report]
  (let [content (:artifact/content report)
        target {:cluster "staging" :namespace "operations" :namespace-uid "ns-uid" :workload-uid "svc-uid"}]
    {:effect/id (random-uuid)
     :workflow-run/id (:execution/id ctx)
     :opsv/policy-apply
     {:opsv/operation :apply
      :opsv/evidence-bundle-id (get-in ctx [:execution/input :opsv/evidence-bundle-id])
      :candidate/hash (:candidate/hash content)
      :opsv/policy-hash (:opsv/policy-hash content)
      :verification/report {:artifact/id (:artifact/id report)
                            :content/hash (get-in report [:artifact/metadata :content/hash])}
      :rollback/plan {:artifact/id (random-uuid) :content/hash (hash/content-hash :plan)}
      :opsv/target-environment (:cluster target)
      :runtime/target target
      :kubernetes/context (:cluster target)
      :opsv/resources [{:api-version "apps/v1" :kind "Deployment" :namespace (:namespace target)
                        :name "service" :uid (:workload-uid target) :resource-version "19"}]
      :opsv/payload-hash (hash/content-hash :patch)
      :opsv/postconditions-hash (hash/content-hash :conditions)}}))

(defn- ^{:stratum 0} without-acknowledgement [ctx bundle-id material-id]
  (let [assembly (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx) bundle-id)
        incomplete (update assembly :opsv/artifact-refs disj material-id)]
    (assoc ctx :opsv/evidence-assembly-store (evidence/restore-opsv-assembly-store incomplete))))

(defn- ^{:stratum 0} hide-one [read! hidden-id]
  (fn [directory id] (when (not= hidden-id id) (read! directory id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prove-retained-lineage [ctx directory baseline]
  (let [calls (atom [])
        prepare (partial verification/prepare calls (verification/observations baseline))
        measure (partial verification/measure calls directory
                         (verification/observations (merge baseline (environment/changes))))
        ready (assoc-in ctx [:execution/opts :opsv/adapter]
                        (phase/functional-adapter identity identity prepare measure))
        verified (storage/step ready [:opsv/verify phase/verify])
        ids (:opsv/phase-artifact-ids (support/phase-output verified :opsv/verify))
        report (artifact/read-published directory (:verification-lineage ids))
        proposal (intent verified report)
        bundle-id (get-in proposal [:opsv/policy-apply :opsv/evidence-bundle-id])]
    (doseq [field [:verification-lineage :verification :verification-environment :verification-measurements]]
      (probe/check! (get ids field) #(apply-verification/read-verified-report! verified proposal)))
    (is (= (get-in proposal [:opsv/policy-apply :verification/report])
           (apply-verification/read-verified-report! verified proposal)))
    (is (= :invalid-input (:anomaly/type (apply-verification/read-verified-report!
                                          verified (assoc proposal :workflow-run/id (random-uuid))))))
    (doseq [field [:candidate/hash :opsv/policy-hash [:verification/report :content/hash]]]
      (let [altered (assoc-in proposal (into [:opsv/policy-apply] (if (vector? field) field [field]))
                              (hash/content-hash :different))]
        (is (= :conflict (:anomaly/type (apply-verification/read-verified-report! verified altered))))))
    (doseq [field [:verification-lineage :verification :verification-environment]]
      (let [incomplete (without-acknowledgement verified bundle-id (get ids field))]
        (is (= :conflict (:anomaly/type (apply-verification/read-verified-report! incomplete proposal))))))
    (with-redefs [artifact/read-published (hide-one artifact/read-published (:verification-measurements ids))]
      (is (= :unavailable (:anomaly/type (apply-verification/read-verified-report! verified proposal)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} permanent-intent-requires-readable-and-acknowledged-successful-verification-lineage
  (verification/with-context prove-retained-lineage))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.retained-apply-verification-integration-test))
