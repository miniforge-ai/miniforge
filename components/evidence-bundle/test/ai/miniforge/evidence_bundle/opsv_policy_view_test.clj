;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-policy-view-test
  (:require [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.evidence-bundle.opsv-test-fixtures :as fixture]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} alternate-policy-hash
  "Distinguish the second proposal from the original policy fixture."
  "sha256:alternate-policy")

(def ^{:stratum 0 :private true} alternate-policy-id
  "Link the alternate proposal to its own artifact, not to the policy diff."
  #uuid "00000000-0000-0000-0000-000000000113")

(deftest ^{:stratum 0} test-sealed-verification-outcome-and-provenance-survive-edn-round-trip
  (doseq [[passed? status] [[true :verified] [false :failed]]]
    (let [section (assoc-in fixture/opsv-evidence [:opsv/verification :passed?] passed?)
          bundle (fixture/published-bundle section)
          decoded (-> bundle evidence/encode-bundle-edn evidence/decode-bundle-edn)
          view (evidence/opsv-policy-state decoded)
          [row] (:policy-state/candidates view)]
      (is (= fixture/canonical-bundle-id (:evidence-bundle/id view)))
      (is (= fixture/workflow-id (:evidence-bundle/workflow-id view)))
      (is (= status (:policy-candidate/status row)))
      (is (= (first (:opsv/policy-proposals section)) (dissoc row :policy-candidate/status)))
      (is (= :unknown (:policy-state/current view))))))

(deftest ^{:stratum 0} test-policy-view-refuses-absent-unsealed-tampered-and-unlinked-evidence
  (let [bundle (fixture/published-bundle fixture/opsv-evidence)
        unsealed (dissoc bundle :evidence/content-hash)
        tampered (update-in bundle [:evidence/opsv :opsv/verification :passed?] not)
        unlinked (update fixture/opsv-evidence :opsv/artifact-refs
                         #(filterv (partial not= fixture/policy-artifact-id) %))]
    (doseq [input [nil fixture/base-bundle unsealed tampered (fixture/published-bundle unlinked)]]
      (is (nil? (evidence/opsv-policy-state input))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-run-level-verdict-does-not-label-multiple-proposals
  (let [proposal (first (:opsv/policy-proposals fixture/opsv-evidence))
        alternate (assoc proposal :policy-hash alternate-policy-hash :artifact-id alternate-policy-id)
        section (-> fixture/opsv-evidence
                    (update :opsv/policy-proposals conj alternate)
                    (update :opsv/artifact-refs conj alternate-policy-id))
        rows (:policy-state/candidates (evidence/opsv-policy-state (fixture/published-bundle section)))]
    (is (= [:proposed :proposed] (mapv :policy-candidate/status rows)))
    (is (= (:opsv/policy-proposals section) (mapv #(dissoc % :policy-candidate/status) rows)))))

(comment (clojure.test/run-tests 'ai.miniforge.evidence-bundle.opsv-policy-view-test))
