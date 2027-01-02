;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-native-recovery-evidence-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.boundary.native-recovery-evidence :as proof]
            [ai.miniforge.phase-opsv.boundary.retained-recovery-plan :as plan]
            [ai.miniforge.phase-opsv.kubernetes-baseline-recovery-fixtures :as baseline]
            [ai.miniforge.phase-opsv.kubernetes-baseline-recovery-schema :as schema]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-material :as material]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-retention-fixtures :as fixtures]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reject-legacy [ctx read! [kind type content-key] output]
  (let [legacy (protected/record ctx kind type (get output content-key) nil)
        id (:artifact/id legacy)
        claimed (-> output
                    (assoc-in [:opsv/phase-artifact-ids kind] id)
                    (assoc :opsv/phase-produced-artifact-refs [id]))
        assembly (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx)
                                             (get-in ctx [:execution/input :opsv/evidence-bundle-id]))
        acknowledged (update assembly :opsv/artifact-refs conj id)]
    (is (true? (protected/valid? ctx legacy)))
    (with-redefs [artifact/read-published (constantly legacy)
                  evidence/get-opsv-assembly (constantly acknowledged)]
      (is (= :conflict (:anomaly/type (read! claimed)))))))

(deftest ^{:stratum 0} failed-evidence-reads-stop-before-assembly-lookup
  (let [id (random-uuid)
        output {:opsv/phase-artifact-ids {:native-load-quiescence id}}
        calls (atom 0)]
    (doseq [category [:fault :fatal]]
      (let [failure (anomaly/anomaly category "injected evidence failure" {})]
        (with-redefs [artifact/read-published (constantly failure)
                      evidence/get-opsv-assembly (fn [& _] (swap! calls inc))]
          (is (identical? failure (proof/read! {} {} {} material/material output)))
          (is (zero? @calls)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-evidence [{:keys [ctx pod request] :as fixture}]
  (let [input (dissoc request :effect/id)
        reference (plan/read! ctx (:recovery/input input) (:recovery/artifact-ref input))
        [output _] (fixtures/retain fixture (fixtures/routes fixture pod))
        read! (partial proof/read! ctx input reference material/material)
        id (get-in output [:opsv/phase-artifact-ids :native-load-quiescence])
        assembly (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx)
                                             (get-in ctx [:execution/input :opsv/evidence-bundle-id]))]
    (is (not (anomaly/anomaly? reference)))
    (is (uuid? id))
    (is (= output (read! output)))
    (reject-legacy ctx read! material/material output)
    (doseq [path [[:recovery/artifact-ref]
                  [:recovery/plan :comparison/artifact-ref]
                  [:recovery/plan :recovery/binding :workflow/id]]]
      (let [foreign (assoc-in reference path (random-uuid))
            result (proof/read! ctx input foreign material/material output)]
        (is (= :conflict (:anomaly/type result)) (pr-str path))))
    (doseq [changed [(assoc output :opsv/phase-produced-artifact-refs [])
                     (assoc-in output [:opsv/native-load-quiescence :recovery/hash] :foreign)]]
      (is (anomaly/anomaly? (read! changed))))
    (doseq [changed [(dissoc assembly :opsv.assembly/status)
                     (assoc assembly :opsv/artifact-refs {id true})
                     (assoc assembly :evidence-bundle/workflow-id (random-uuid))
                     (update assembly :opsv/artifact-refs disj id)]]
      (with-redefs [evidence/get-opsv-assembly (constantly changed)]
        (is (anomaly/anomaly? (read! output)))))))

(defn- ^{:stratum 1} check-baseline [{:keys [ctx native] :as fixture}]
  (let [input (baseline/verification-input fixture)
        reference (plan/read! ctx (:recovery/input input) (:recovery/artifact-ref input))
        [output] (baseline/verify fixture (:routes native))
        read! (partial proof/read! ctx input)]
    (is (true? (get-in output [:opsv/baseline-recovery :verification/passed?])))
    (is (= output (read! reference schema/material output)))
    (reject-legacy ctx (partial read! reference schema/material) schema/material output)
    (let [changed (assoc-in reference [:recovery/plan :comparison/hash] (random-uuid))]
      (is (= :conflict (:anomaly/type (read! changed schema/material output)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} protected-report-requires-current-well-formed-acknowledgement-test
  (fixtures/with-created check-evidence))

(deftest ^{:stratum 2} baseline-proof-refers-to-the-admitted-comparison-test
  (baseline/with-input check-baseline))
