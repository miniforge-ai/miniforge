;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.verification-lineage-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.phase-opsv.artifact-boundary :as boundary]
            [ai.miniforge.phase-opsv.artifact-test-support :as storage]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.test-support :as support]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} synthesized [ctx]
  (reduce storage/step ctx (take 5 support/handlers)))

(defn- ^{:stratum 0} run-verification [ctx]
  (support/phase-output (storage/step ctx [:opsv/verify phase/verify]) :opsv/verify))

(defn- ^{:stratum 0} artifact-id [output kind]
  (get-in output [:opsv/phase-artifact-ids kind]))

(defn- ^{:stratum 0} assert-reference [directory id reference]
  (let [stored (artifact/read-published directory id)]
    (is (= (:artifact/id stored) id (:artifact/id reference)))
    (is (= (get-in stored [:artifact/metadata :content/hash]) (:content/hash reference)))))

(defn- ^{:stratum 0} failing-criteria [ctx]
  (assoc-in ctx [:execution/phase-results :opsv/synthesize :result :output
                 :opsv/experiment-pack :experiment-pack/success-criteria :criteria 0 :criterion/expected] 0.1))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} assert-lineage [directory candidate-hash output]
  (let [id (artifact-id output :verification-lineage)
        report (artifact/read-published directory id)
        content (:artifact/content report)
        run (:opsv/verification-run output)]
    (is (= :opsv-verification-report (:artifact/type report)))
    (is (contains? (set (:opsv/phase-produced-artifact-refs output)) id))
    (is (= (:verification/id run) (:verification/id content)))
    (is (= candidate-hash (:candidate/hash run) (:candidate/hash content)))
    (is (= (:experiment-pack/hash run) (:experiment-pack/hash content)))
    (is (= (:opsv/policy-hash output) (:opsv/policy-hash content)))
    (is (not= candidate-hash (:opsv/policy-hash content)))
    (doseq [[kind field] [[:policy :verification/published-policy]
                          [:verification :verification/verdict]
                          [:verification-measurements :verification/measurements]]]
      (assert-reference directory (artifact-id output kind) (get content field)))))

(defn- ^{:stratum 1} verify-rejected-attempt [ctx _directory]
  (let [output (run-verification (failing-criteria (synthesized ctx)))]
    (is (false? (get-in output [:opsv/verification-result :passed?])))
    (is (uuid? (artifact-id output :verification)))
    (is (nil? (artifact-id output :verification-lineage)))))

(defn- ^{:stratum 1} verify-policy-hash-mismatch [ctx _directory]
  (let [ready (synthesized ctx)
        verified (phase/verify ready)
        wrong-hash (get-in verified [:opsv/verification-run :candidate/hash])
        mismatched (assoc verified :opsv/policy-hash wrong-hash)
        output (boundary/publish-with-exception-handling ready :opsv/verify mismatched)]
    (is (true? (get-in output [:opsv/verification-result :passed?])))
    (is (uuid? (artifact-id output :verification)))
    (is (nil? (artifact-id output :verification-lineage)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} successful-lineage-is-specific-to-one-measured-attempt-test
  (storage/with-context
   (fn [ctx directory]
     (let [ready (synthesized ctx)
           original (:opsv/policy-hash (support/phase-output ready :opsv/synthesize))
           first-attempt (run-verification ready)
           second-attempt (run-verification ready)]
       (is (= (:opsv/verification-result first-attempt) (:opsv/verification-result second-attempt)))
       (doseq [output [first-attempt second-attempt]]
         (assert-lineage directory original output))
       (is (not= (artifact-id first-attempt :verification-lineage)
                 (artifact-id second-attempt :verification-lineage)))))))

(deftest ^{:stratum 2} failed-verification-does-not-publish-success-lineage-test
  (storage/with-context verify-rejected-attempt))

(deftest ^{:stratum 2} an-unrelated-policy-hash-cannot-acquire-success-lineage-test
  (storage/with-context verify-policy-hash-mismatch))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.verification-lineage-test))
