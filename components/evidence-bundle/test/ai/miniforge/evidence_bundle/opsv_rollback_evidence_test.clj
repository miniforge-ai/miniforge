;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.opsv-rollback-evidence-test
  (:require [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.evidence-bundle.opsv-test-fixtures :as fixture]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} rollback-path
  [:opsv/actuation :rollback])

(def ^{:stratum 0 :private true} disposition-id
  "The retained rollback disposition, separate from the policy diff."
  #uuid "00000000-0000-0000-0000-000000000114")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-rollback [status refs]
  (-> fixture/opsv-evidence
      (update-in rollback-path assoc :status status :artifact-refs refs)
      (update :opsv/artifact-refs into refs)
      fixture/published-bundle))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-sealed-rollback-status-and-reference-survive-edn
  (doseq [[status refs] [[:not-required []] [:not-triggered []]
                         [:succeeded []] [:failed []]
                         [:unresolved [disposition-id]]]]
    (let [bundle (with-rollback status refs)
          reopened (-> bundle evidence/encode-bundle-edn evidence/decode-bundle-edn)
          path (into [:evidence/opsv] rollback-path)]
      (is (true? (:valid? (evidence/validate-published-bundle reopened))))
      (is (= status (get-in reopened (conj path :status))))
      (is (= refs (get-in reopened (conj path :artifact-refs)))))))

(deftest ^{:stratum 2} test-sealed-rollback-refuses-unknown-or-unsubstantiated-status
  (doseq [[status refs] [[:unresolved []] [:unknown [disposition-id]]]]
    (is (false? (:valid? (evidence/validate-published-bundle (with-rollback status refs)))))))

(deftest ^{:stratum 2} test-sealed-rollback-refuses-a-reference-outside-the-evidence
  (let [bundle (with-rollback :unresolved [disposition-id])
        section (update (:evidence/opsv bundle) :opsv/artifact-refs
                        #(filterv (partial not= disposition-id) %))
        reopened (fixture/published-bundle section)
        report (evidence/validate-published-bundle reopened)]
    (is (false? (:valid? report)))
    (is (some #(= :unlinked-rollback-evidence (:code %)) (:errors report)))))

(comment (clojure.test/run-tests 'ai.miniforge.evidence-bundle.opsv-rollback-evidence-test))
