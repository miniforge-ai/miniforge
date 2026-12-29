;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.signature-test
  (:require
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.execution-grant.opsv-issuance-fixtures :as opsv]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as custody]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-10-29T00:00:00Z"))

(defn- ^{:stratum 0} tmp-dir
  "A fresh directory as a canonical path: the store refuses linked
   components such as macOS's /var."
  []
  (.getCanonicalPath (.toFile (Files/createTempDirectory "grant-signature" (into-array FileAttribute [])))))

(def ^{:stratum 0} inst-types
  "Each `inst?` type a caller may pass as a timestamp, built from an Instant."
  {:util-date #(Date/from %)
   :sql-date #(java.sql.Date. (.toEpochMilli ^Instant %))
   :sql-time #(java.sql.Time. (.toEpochMilli ^Instant %))})

(def ^{:stratum 0} unencodable-scope-values
  "Values `Scope` admits that the canonical encoder refuses."
  {:char \a :object (Object.) :lone-surrogate (str (char 0xD800))})

(def ^{:stratum 0} merge-request
  {:workflow-run/id (random-uuid)
   :workflow-run/status :running
   :effect/id (random-uuid)
   :effect/class :effect/merge
   :effect/preflight {:preflight/type :preflight/merge-readiness :preflight/result :allow}
   :pr/repo "miniforge-ai/miniforge"
   :pr/number 7
   :pr/head-sha "0123456789abcdef0123456789abcdef01234567"})

(def ^{:stratum 0} key-service
  "A custody whose key ids and signatures are not the local adapter's hex."
  (let [signature {:signature/key-id "keys/runtime/1" :signature/value "c2lnbmVk/+="}]
    (reify custody/KeyCustody
      (key-id [_] (:signature/key-id signature))
      (sign [_ _] signature)
      (verify [_ _ claimed] (= signature claimed)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reloaded
  "`g` as a store gives it back."
  [g]
  (let [dir (tmp-dir)]
    (grant/register! dir g)
    (grant/current dir (:grant/id g))))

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

(deftest ^{:stratum 2} any-inst-timestamp-issues-and-delegates-a-verifying-grant-test
  (doseq [[label ->inst] inst-types]
    (testing (str (name label) " timestamps → signed grants that verify after the store reads them back")
      (let [at (->inst now)
            parent (grant/issue (assoc issue-options :expires-at (->inst (.plusSeconds now 600))) at)
            child (grant/delegate parent {:principal "agent:reviewer"
                                          :scope (:grant/scope parent)
                                          :constraints {:constraint/max-count 1}
                                          :expires-at (->inst (.plusSeconds now 300))}
                                  at)
            dir (tmp-dir)]
        (is (grant/signed? parent))
        (is (grant/signed? child))
        (grant/register! dir child)
        (is (grant/signed? (grant/current dir (:grant/id child))))))))

(deftest ^{:stratum 2} a-grant-is-signed-by-the-custody-in-use-test
  (testing "given another custody, such as a key service → its signature is kept, stored and verified"
    (with-redefs [signing/runtime-custody (constantly key-service)]
      (let [g (grant/issue issue-options now)]
        (is (grant/valid? g))
        (is (= "keys/runtime/1" (get-in g [:grant/signature :signature/key-id])))
        (is (grant/signed? (reloaded g))))))
  (testing "given another runtime's key → its grant does not verify here"
    (let [g (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
              (grant/issue issue-options now))]
      (is (grant/valid? g))
      (is (not (grant/signed? g))))))

(deftest ^{:stratum 2} a-custody-that-cannot-sign-issues-nothing-test
  (let [g (grant/issue issue-options now)]
    ;; A directory where the key file should be.
    (with-redefs [signing/runtime-custody (constantly (signing/file-custody (tmp-dir)))]
      (is (= :unavailable (:anomaly/type (grant/issue issue-options now))))
      (is (not (grant/signed? g)) "nor can it verify a grant it signed before"))))

(deftest ^{:stratum 2} a-grant-stored-before-signatures-named-their-key-still-verifies-test
  (let [stored (reloaded (update (grant/issue issue-options now) :grant/signature :signature/value))]
    (is (string? (:grant/signature stored)))
    (is (grant/signed? stored))
    (is (not (grant/signed? (assoc-in stored [:grant/scope :pr/number] 8))))))

(deftest ^{:stratum 2} a-scope-the-signature-cannot-encode-is-invalid-input-test
  (let [parent (grant/issue issue-options now)]
    (doseq [[label value] unencodable-scope-values]
      (testing (str "a scope holding a " (name label) " → :invalid-input naming the grant and the fault, not a throw")
        (let [refused (grant/issue (assoc-in issue-options [:scope :tag] value) now)]
          (is (= :invalid-input (:anomaly/type refused)))
          (is (uuid? (get-in refused [:anomaly/data :grant/id])))
          (is (string? (get-in refused [:anomaly/data :error]))))
        (is (= :invalid-input
               (:anomaly/type (grant/delegate parent {:principal "agent:reviewer"
                                                      :scope (assoc (:grant/scope parent) :tag value)
                                                      :constraints {:constraint/max-count 1}
                                                      :expires-at (.plusSeconds now 300)}
                                              now))))))))
