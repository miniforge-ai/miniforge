;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.candidate-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.publication-fixtures :refer [with-directory]]
            [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-12-18T00:00:00Z"))

(def ^{:stratum 0} expiry (Instant/parse "2026-12-19T00:00:00Z"))

(defn- ^{:stratum 0} released-input [value labels]
  {:input/sha256 (artifact/content-digest value) :context/labels labels})

(defn- ^{:stratum 0} scope [] {:tenant/id (random-uuid) :run/id (random-uuid)})

(def ^{:stratum 0} forged-payload
  {:artifact/id #uuid "00000000-0000-0000-0000-000000000001" :candidate/labels #{:fixture/public}
   :candidate/disposition :accepted :candidate/scope {:tenant/id #uuid "00000000-0000-0000-0000-000000000002"
                                                      :run/id #uuid "00000000-0000-0000-0000-000000000003"}
   :body "synthetic canary"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} context []
  {:artifact/id (random-uuid)
   :candidate/scope (scope)
   :candidate/inputs [(released-input "fixture-public" #{:fixture/public})
                      (released-input "fixture-restricted" #{:fixture/restricted})]
   :candidate/retain-until expiry})

(defn- ^{:stratum 1} access [context]
  (assoc (select-keys context [:artifact/id :candidate/scope])
         :access/allowed-labels #{:fixture/public :fixture/restricted}
         :access/at now))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} candidate-provenance-and-restrictions-survive-reopen-test
  (with-directory
    (fn [directory]
      (let [context (context)
            first-store (artifact/directory-publication-storage directory)
            retained (artifact/publish-candidate! first-store context forged-payload)
            next-store (artifact/directory-publication-storage directory)
            inspected (artifact/inspect-candidate next-store (access context))
            record (:artifact/content inspected)]
        (is (= retained inspected))
        (is (= (:artifact/id context) (:artifact/id inspected)))
        (is (= (:candidate/scope context) (:candidate/scope record)))
        (is (= (:candidate/inputs context) (:candidate/inputs record)))
        (is (= #{:fixture/public :fixture/restricted} (:candidate/labels record)))
        (is (= :unaccepted (:candidate/disposition record)))
        (is (= (artifact/content-digest forged-payload) (:candidate/sha256 record)))
        (is (= forged-payload (:candidate/payload record)))))))

(deftest ^{:stratum 2} candidate-inspection-rechecks-current-permissions-test
  (let [store (artifact/memory-publication-storage) context (context)
        permission (access context)
        retained (artifact/publish-candidate! store context forged-payload)]
    (is (= retained (artifact/inspect-candidate store permission)))
    (doseq [denied [(assoc-in permission [:candidate/scope :tenant/id] (random-uuid))
                    (assoc-in permission [:candidate/scope :run/id] (random-uuid))
                    (assoc permission :access/allowed-labels #{:fixture/public})
                    (assoc permission :access/allowed-labels #{})
                    (assoc permission :access/at expiry)
                    (assoc permission :access/at (.plusSeconds expiry 1))
                    (dissoc permission :access/allowed-labels)
                    (assoc permission :artifact/id (random-uuid))]]
      (let [answer (artifact/inspect-candidate store denied)]
        (is (= :unauthorized (:anomaly/type answer)))
        (is (nil? (:artifact/content answer)))))
    (is (= retained (artifact/inspect-candidate store permission)))))

(deftest ^{:stratum 2} candidate-retry-cannot-replace-identity-or-labels-test
  (let [store (artifact/memory-publication-storage) context (context)
        retained (artifact/publish-candidate! store context forged-payload)]
    (is (= retained (artifact/publish-candidate! store context forged-payload)))
    (doseq [[trusted payload] [[(update context :candidate/inputs subvec 0 1) forged-payload]
                               [(assoc context :candidate/scope (scope)) forged-payload]
                               [context "replacement"]]]
      (is (= :conflict (:anomaly/type (artifact/publish-candidate! store trusted payload)))))
    (is (= retained (artifact/inspect-candidate store (access context))))))

(deftest ^{:stratum 2} candidate-publication-refuses-missing-labels-and-forged-context-test
  (let [store (artifact/memory-publication-storage) context (context)]
    (doseq [invalid [(assoc context :candidate/inputs [])
                     (assoc-in context [:candidate/inputs 0 :context/labels] #{})
                     (assoc-in context [:candidate/inputs 0 :input/sha256] "bad")
                     (assoc context :candidate/labels #{:fixture/public})
                     (assoc context :candidate/disposition :accepted)
                     (dissoc context :candidate/retain-until)]]
      (is (= :invalid-input (:anomaly/type (artifact/publish-candidate! store invalid forged-payload)))))
    (is (empty? (artifact/list-published store)))))

(deftest ^{:stratum 2} ordinary-publications-have-no-candidate-access-test
  (let [store (artifact/memory-publication-storage) context (context)
        ordinary (artifact/build-artifact {:id (:artifact/id context) :type :manifest :version "1.0.0"
                                           :content forged-payload})]
    (is (= ordinary (artifact/publish! store ordinary)))
    (is (= :unauthorized (:anomaly/type (artifact/inspect-candidate store (access context)))))))

(deftest ^{:stratum 2} malformed-candidate-records-are-refused-test
  (let [context (context)
        valid (artifact/publish-candidate! (artifact/memory-publication-storage) context forged-payload)]
    (doseq [[changed expected] [[(assoc-in valid [:artifact/content :candidate/labels] #{:fixture/public}) :unauthorized]
                                [(assoc-in valid [:artifact/content :candidate/disposition] :accepted) :unauthorized]
                                [(assoc-in valid [:artifact/content :candidate/payload] "substituted") :fault]]]
      (let [store (artifact/memory-publication-storage)]
        (is (= changed (artifact/publish! store changed)))
        (is (= expected (:anomaly/type (artifact/inspect-candidate store (access context)))))))))

(deftest ^{:stratum 2} candidate-content-identity-survives-printer-settings-test
  (let [store (artifact/memory-publication-storage) context (context)
        payload (array-map :z #{:restricted :public} :a ["first" "second"])
        retained (binding [*print-level* 0 *print-length* 1]
                   (artifact/publish-candidate! store context payload))]
    (is (= "8dbdb5a5502cc193bb929e1a51805496213f661a8f880542134192874ffd5132"
           (artifact/content-digest payload)
           (get-in retained [:artifact/content :candidate/sha256])))
    (is (= retained (artifact/inspect-candidate store (access context))))))
