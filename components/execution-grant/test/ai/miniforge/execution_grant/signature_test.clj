;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.signature-test
  (:require
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.execution-grant.opsv-issuance-fixtures :as opsv]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-10-29T00:00:00Z"))

(defn- ^{:stratum 0} tmp-dir []
  (str (.toFile (Files/createTempDirectory "grant-signature" (into-array FileAttribute [])))))

(def ^{:stratum 0} merge-request
  {:workflow-run/id (random-uuid)
   :workflow-run/status :running
   :effect/id (random-uuid)
   :effect/class :effect/merge
   :effect/preflight {:preflight/type :preflight/merge-readiness :preflight/result :allow}
   :pr/repo "miniforge-ai/miniforge"
   :pr/number 7
   :pr/head-sha "0123456789abcdef0123456789abcdef01234567"})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} issue-options
  {:principal "runtime:workflow-run/test"
   :effect-class :effect/merge
   :scope {:pr/repo "miniforge-ai/miniforge" :pr/number 7}
   :constraints {:constraint/max-count 1}
   :delegable? true
   :expires-at (.plusSeconds now 600)})

(deftest ^{:stratum 1} grants-issued-for-an-effect-are-signed-test
  (doseq [[label request] [[:merge merge-request]
                           [:opsv-trial-apply (opsv/request :effect/deploy :trial-apply)]
                           [:opsv-start-load (opsv/request :effect/load-test :start-load)]]]
    (testing (name label)
      (let [g (grant/issue-for-effect (tmp-dir) request now)]
        (is (grant/valid? g))
        (is (grant/signed? g))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} issued-grants-carry-a-runtime-signature-test
  (let [g (grant/issue issue-options now)]
    (is (grant/valid? g))
    (is (grant/signed? g))
    (is (not (grant/signed? (assoc-in g [:grant/scope :pr/number] 8))))
    (is (not (grant/signed? (dissoc g :grant/signature))))
    (is (grant/signed? (grant/revoke g :revocation/operator now))
        "revocation does not invalidate the issued signature")))

(deftest ^{:stratum 2} delegated-grants-are-signed-afresh-test
  (let [parent (grant/issue issue-options now)
        child (grant/delegate parent {:principal "agent:reviewer"
                                      :scope (:grant/scope parent)
                                      :constraints {:constraint/max-count 1}
                                      :expires-at (.plusSeconds now 300)}
                              now)]
    (is (grant/signed? child))
    (is (not= (:grant/signature parent) (:grant/signature child)))
    (is (= :unauthorized
           (:anomaly/type (grant/delegate (dissoc parent :grant/signature)
                                          {:principal "agent:reviewer"
                                           :scope (:grant/scope parent)
                                           :constraints {:constraint/max-count 1}
                                           :expires-at (.plusSeconds now 300)}
                                          now)))
        "a parent the runtime did not sign is not delegated from")))
