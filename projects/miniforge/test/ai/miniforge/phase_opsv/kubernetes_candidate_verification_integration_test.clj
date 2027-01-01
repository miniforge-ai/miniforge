;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-candidate-verification-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.boundary.kubernetes-baseline-recovery :as recovery]
            [ai.miniforge.phase-opsv.boundary.kubernetes-candidate-verification :as candidate]
            [ai.miniforge.phase-opsv.boundary.retained-recovery-plan :as plan]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-baseline-recovery-fixtures :as baseline]
            [ai.miniforge.phase-opsv.kubernetes-candidate-verification-fixtures :as fixtures]
            [ai.miniforge.phase-opsv.kubernetes-inventory-fixtures :as inventory]
            [ai.miniforge.phase-opsv.kubernetes-preparation-fixtures :as preparation]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-fixtures :as trial]
            [ai.miniforge.phase-opsv.kubernetes-verification-fixtures :as native]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-admission [verify! ctx input]
  (let [reads (atom 0)
        stop (anomaly/anomaly :unavailable "retained read reached" {})]
    (with-redefs [plan/read! (fn [& _] (swap! reads inc) stop)]
      (is (= :invalid-input (:anomaly/type (verify! {} {}))))
      (is (= :invalid-input (:anomaly/type (verify! ctx (assoc input :approved? true)))))
      (is (zero? @reads))
      (is (= stop (verify! ctx input)))
      (is (= 1 @reads)))))

(defn- ^{:stratum 0} check-retained [{:keys [ctx plan-id input]} output]
  (let [report (:opsv/native-candidate-environment output)
        id (get-in output [:opsv/phase-artifact-ids :native-candidate-environment])
        value (artifact/read-published (get-in ctx [:execution/opts :opsv/artifact-directory]) id)
        assembly (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx)
                                             (get-in ctx [:execution/input :opsv/evidence-bundle-id]))]
    (is (uuid? id))
    (is (contains? (:opsv/artifact-refs assembly) id))
    (is (= :opsv-verification-report (:artifact/type value)))
    (is (= :native-candidate-environment (:verification/kind report)))
    (is (= report (:artifact/content value)))
    (is (= plan-id (:recovery/artifact-ref report)))
    (is (= (get-in input [:load :request :comparison/pin]) (:comparison/pin report)))
    (is (protected/valid? ctx value))
    (is (not-any? #(contains? report %) [:slo/passed? :stability/passed? :load/quiescence :load/absent? :recovery/verified?]))))

(defn- ^{:stratum 0} check-refused [transform fixture]
  (let [[output calls] (fixtures/verify (transform fixture) (:candidate/routes fixture))]
    (is (anomaly/anomaly? output))
    (is (empty? calls))))

(defn- ^{:stratum 0} check-unacknowledged [publish-var failure fixture]
  (let [[output calls] (with-redefs-fn {publish-var (constantly failure)}
                         #(fixtures/verify fixture (:candidate/routes fixture)))]
    (is (anomaly/anomaly? output))
    (is (seq calls))
    (is (empty? (get-in output [:anomaly/data :opsv/phase-output :opsv/phase-produced-artifact-refs])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} native-admission-precedes-retained-reads-even-for-internal-callers-test
  (fixtures/with-input
    (fn [{:keys [ctx] :as fixture}]
      (doseq [verify! [candidate/verify! phase/verify-kubernetes-candidate-environment!]]
        (check-admission verify! ctx (:candidate/input fixture)))
      (doseq [verify! [recovery/verify! phase/verify-kubernetes-baseline-recovery!]]
        (check-admission verify! ctx (baseline/verification-input fixture))))))

(defn- ^{:stratum 1} check-candidate [fixture]
  (let [[output calls] (fixtures/verify fixture (:candidate/routes fixture))
        report (:opsv/native-candidate-environment output)
        [rollback _] (baseline/verify fixture (:candidate/routes fixture))]
    (is (not (anomaly/anomaly? output)))
    (is (true? (:verification/passed? report)))
    (is (false? (get-in rollback [:opsv/baseline-recovery :verification/passed?])))
    (is (seq (get-in report [:comparison/original :environment/raw-observations])))
    (is (seq (get-in report [:comparison/observed :environment/raw-observations])))
    (is (seq calls))
    (is (every? #(= :get (:method %)) calls))
    (check-retained fixture output)))

(defn- ^{:stratum 1} check-drift [transform fixture]
  (let [[output calls] (fixtures/verify fixture (transform (:candidate/routes fixture)))
        report (:opsv/native-candidate-environment output)]
    (is (not (anomaly/anomaly? output)))
    (is (false? (:verification/passed? report)))
    (is (anomaly/anomaly? (:comparison/result report)))
    (is (= 1 (count (baseline/drift-events fixture))))
    (is (every? #(= :get (:method %)) calls))
    (check-retained fixture output)))

(deftest ^{:stratum 1} candidate-inputs-require-current-retained-lineage-and-exact-provider-without-effect-authority-test
  (doseq [transform [#(assoc-in % [:candidate/input :recovery/artifact-ref] (random-uuid))
                     #(assoc-in % [:candidate/input :trial/provider :kubernetes/context] "foreign-context")
                     #(assoc-in % [:candidate/input :recovery/input :load :request :comparison/pin :comparison/hash] "foreign")
                     #(assoc-in % [:ctx :execution/opts :opsv/recovery-plan-admission :recovery/approved-plan-hashes] #{})
                     #(assoc-in % [:candidate/input :approved?] true)
                     #(assoc-in % [:candidate/input :effect/id] (random-uuid))]]
    (fixtures/with-input (partial check-refused transform))))

(deftest ^{:stratum 1} candidate-publication-and-assembly-acknowledgement-are-required-test
  (let [failure (anomaly/anomaly :unavailable "injected publication failure" {})]
    (fixtures/with-input (partial check-unacknowledged #'artifact/publish! failure))
    (fixtures/with-input (partial check-unacknowledged #'evidence/accumulate-opsv-evidence! nil))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} native-candidate-is-compared-to-the-predeclared-contract-not-rollback-or-slo-success-test
  (fixtures/with-input check-candidate))

(deftest ^{:stratum 2} unchanged-original-cannot-masquerade-as-the-candidate-population-test
  (fixtures/with-input #(check-drift (constantly (get-in % [:native :routes])) %)))

(deftest ^{:stratum 2} candidate-rejects-configuration-drift-foreign-physical-roots-and-unbounded-count-test
  (doseq [transform [preparation/changed-configuration
                     #(assoc-in % [native/cluster-path "metadata" "uid"] "foreign-cluster")
                     #(assoc-in % [inventory/namespace-path "metadata" "uid"] "foreign-namespace")
                     #(assoc-in % [inventory/deployment-path "metadata" "uid"] "foreign-workload")
                     #(assoc-in % [inventory/deployment-path "spec" "replicas"] trial/out-of-bounds-count)]]
    (fixtures/with-input (partial check-drift transform))))

(deftest ^{:stratum 2} candidate-permits-only-predeclared-replica-churn-test
  (fixtures/with-input #(check-candidate (update % :candidate/routes fixtures/replacement-routes))))

(deftest ^{:stratum 2} candidate-projection-uses-candidate-bounds-not-the-recovery-population-limit-test
  (fixtures/with-input #(check-candidate (assoc % :candidate/routes (fixtures/upper-bound-routes %)))))
