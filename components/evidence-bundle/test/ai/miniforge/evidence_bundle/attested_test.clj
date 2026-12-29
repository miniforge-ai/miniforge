;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.attested-test
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.evidence-bundle.attempt-history-test :as fixtures]
            [ai.miniforge.evidence-bundle.edn-codec :as codec]
            [ai.miniforge.evidence-bundle.interface.attested :as evidence]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} candidate [id bundle-id]
  {:evidence-bundle/id bundle-id :evidence-bundle/workflow-id id
   :evidence-bundle/created-at #inst "2026-09-30T00:00:00Z"
   :evidence-bundle/version "1.0.0"
   :evidence/intent {:intent/type :update :intent/description "Adjust capacity."
                     :intent/business-reason "Meet latency objectives."
                     :intent/constraints [] :intent/declared-at #inst "2026-09-30T00:00:00Z"}
   :evidence/policy-checks []
   :evidence/event-links [{:event-links/scope-type :workflow :event-links/scope-id id
                           :event-links/from-sequence 0 :event-links/to-sequence 2 :event-links/event-count 3}]
   :evidence/outcome {:outcome/success true :outcome/tier :standard
                      :outcome/sli-measurements [{:sli/name :SLI-1 :sli/value 1.0}]}})

(defn- ^{:stratum 0} rehash [bundle]
  (assoc bundle :evidence/content-hash (hash/content-hash (dissoc bundle :evidence/content-hash))))

(deftest ^{:stratum 0} only-outer-evidence-seals-are-excluded
  (let [{:keys [controller expected]} (fixtures/fixture)
        owner (select-keys expected [:workflow/id :workflow/identity-digest])
        payload {:artifact {:evidence/signature "inner"}}
        seals {:evidence/content-hash "hash" :evidence/signature "outer"}]
    (doseq [kind [:evidence/bundle :workflow/resumed]]
      (let [signed (identity/bind-record controller owner kind "sample" payload)
            verify (partial identity/record-valid? controller owner kind "sample")]
        (is (verify signed))
        (doseq [[k v] seals]
          (is (= (= :evidence/bundle kind) (verify (assoc signed k v)))))
        (is (not (verify (assoc-in signed [:artifact :evidence/signature] "changed"))))
        (is (not (verify (dissoc signed :artifact))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} seal-after-redaction-and-require-the-original-joins
  (let [context (assoc (fixtures/fixture) :bundle-id (random-uuid) :verify-links? (constantly true)
                       :phase-receipts [] :phase-artifacts {})
        base (candidate (get-in context [:expected :workflow/id]) (:bundle-id context))
        now (java.time.Instant/now)
        bundle (evidence/seal context (assoc base :password "sensitive") now)]
    (is (evidence/verified? context bundle))
    (is (= (redaction/marker) (:password bundle)))
    (is (= now (:evidence/sealed-at bundle) (:compliance/created-at bundle)))
    (is (= (:observations context) (:evidence/attempts bundle)))
    (is (not (contains? (:record/binding bundle) :workflow/attempt-id)))
    (is (nil? (evidence/seal context bundle now)))
    (is (nil? (evidence/seal context (assoc base :evidence/runtime-class :worktree) now)))
    (is (nil? (evidence/seal (dissoc context :verify-links?) base now)))
    (doseq [bad [(assoc context :bundle-id (random-uuid))
                 (assoc context :verify-links? (constantly false))
                 (update context :owners pop)]]
      (is (not (evidence/verified? bad bundle))))
    (doseq [bad [(assoc bundle :workflow/spec-digest "forged")
                 (assoc bundle :evidence/execution-mode :local)
                 (update bundle :evidence/attempts pop)
                 (dissoc bundle :record/binding)
                 (assoc-in bundle [:evidence/intent :intent/description] "another")]]
      (is (not (evidence/verified? context (rehash bad)))))))

(deftest ^{:stratum 1} bind-the-persisted-representation
  (let [context (assoc (fixtures/fixture) :bundle-id (random-uuid) :verify-links? (constantly true)
                       :phase-receipts [] :phase-artifacts {})
        base (candidate (get-in context [:expected :workflow/id]) (:bundle-id context))
        now (java.util.Date.)
        bundle (evidence/seal context base now)
        reopened (codec/decode-with-exception-handling (codec/encode bundle))]
    (is (= (.toInstant now) (:evidence/sealed-at reopened)))
    (is (= bundle reopened))
    (let [typed (evidence/seal context (assoc base :extension/data [:first :second]) now)]
      (is (evidence/verified? context typed))
      (is (not (evidence/verified? context (assoc typed :extension/data (list :first :second))))))
    (doseq [lossy [#{1 1.0} {1 :integer 1.0 :double} (list :first :second)]]
      (is (nil? (evidence/seal context (assoc base :extension/data lossy) now))))
    (let [typed (evidence/seal context (assoc base :extension/data {[:first :second] :value}) now)
          changed {(list :first :second) :value}]
      (is (evidence/verified? context typed))
      (is (nil? (evidence/seal context (assoc base :extension/data changed) now)))
      (is (not (evidence/verified? context (rehash (assoc typed :extension/data changed))))))
    (is (evidence/verified? context reopened))
    (is (nil? (evidence/seal context (assoc base :extension/data {:record/binding {} :time now}) now)))))

(deftest ^{:stratum 1} bound-payload-and-metadata-before-scanning
  (let [context (assoc (fixtures/fixture) :bundle-id (random-uuid) :verify-links? (constantly true)
                       :phase-receipts [] :phase-artifacts {})
        base (candidate (get-in context [:expected :workflow/id]) (:bundle-id context))
        now (java.time.Instant/now)]
    (doseq [value [(repeat nil) (nth (iterate vector nil) 256)]]
      (is (nil? (evidence/seal context (assoc base :extension/data value) now)))
      (is (nil? (evidence/seal context (with-meta base {:extra value}) now))))))

(comment ::bundle)
