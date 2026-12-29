;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.accepted-test
  (:require [ai.miniforge.artifact.accepted-fixtures :as f]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.interface.accepted :as accepted]
            [ai.miniforge.artifact.publication-fixtures :refer [with-directory]]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} denied? [answer]
  (and (= :unauthorized (:anomaly/type answer)) (not (contains? answer :accepted/artifact))))

(defn- ^{:stratum 0} ports [{:keys [permit acceptance]}]
  {:authorize! (constantly permit) :read-acceptance! (constantly acceptance)})

(defn- ^{:stratum 0} fixture [store]
  (let [request (f/request)
        artifact (artifact/publish-candidate! store (f/context request) f/canary)
        digest (artifact/content-digest artifact)]
    {:request request :artifact artifact :digest digest
     :permit (f/permit request) :acceptance (f/acceptance request digest)}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} accepted-content-is-readable-after-publication-storage-reopen-test
  (with-directory
    (fn [directory]
      (let [{:keys [request artifact digest acceptance permit]} (fixture (artifact/directory-publication-storage directory))
            requests (atom [])
            lookup (atom [])
            reopened (artifact/directory-publication-storage directory)
            access {:authorize! (fn [asked] (swap! requests conj asked) permit)
                    :read-acceptance! (fn [asked] (swap! lookup conj asked) acceptance)}
            answer (accepted/read! reopened access request)]
        (is (= [request request] @requests))
        (is (= [(:acceptance/binding acceptance)] @lookup))
        (is (= artifact (:accepted/artifact answer)))
        (is (= digest (:accepted/candidate-hash answer)))
        (is (= (:acceptance/proof acceptance) (:accepted/proof answer)))
        (is (= f/canary (get-in answer [:accepted/artifact :artifact/content :candidate/payload])))
        (is (= :unaccepted (get-in answer [:accepted/artifact :artifact/content :candidate/disposition])))))))

(deftest ^{:stratum 1} denied-scope-and-labels-never-consult-acceptance-test
  (let [store (artifact/memory-publication-storage) {:keys [request permit] :as f} (fixture store)
        lookups (atom 0)
        bound (assoc (ports f) :read-acceptance! (fn [_] (swap! lookups inc) nil))]
    (doseq [asked [(assoc request :access/reader-tenant-id (random-uuid))
                   (assoc request :access/reader-id (random-uuid))
                   (assoc-in request [:candidate/scope :run/id] (random-uuid))
                   (assoc request :artifact/id (random-uuid))]]
      (is (denied? (accepted/read! store bound asked))))
    (doseq [refused [nil (assoc permit :access/allowed-labels #{:fixture/public})
                     (assoc permit :access/at f/expiry)]]
      (is (denied? (accepted/read! store (assoc bound :authorize! (constantly refused)) request))))
    (is (zero? @lookups))))

(deftest ^{:stratum 1} only-current-exact-accepted-record-proof-releases-content-test
  (let [store (artifact/memory-publication-storage) {:keys [request acceptance] :as f} (fixture store)]
    (doseq [bad [nil
                 (assoc-in acceptance [:acceptance/proof :proof/decision] :reject)
                 (assoc-in acceptance [:acceptance/proof :proof/run-id] (random-uuid))
                 (assoc-in acceptance [:acceptance/proof :proof/candidate-hash] (artifact/content-digest f/canary))
                 (assoc-in acceptance [:acceptance/proof :proof/policy-revision] "old-policy")
                 (assoc-in acceptance [:acceptance/proof :proof/sha256] "forged")
                 (assoc-in acceptance [:acceptance/binding :candidate/scope :tenant/id] (random-uuid))
                 (assoc-in acceptance [:acceptance/binding :artifact/id] (random-uuid))]]
      (is (denied? (accepted/read! store (assoc (ports f) :read-acceptance! (constantly bad)) request))))))

(deftest ^{:stratum 1} authority-rechecked-after-proof-lookup-test
  (let [store (artifact/memory-publication-storage)
        {:keys [request permit acceptance] :as f} (fixture store)
        current (atom permit)]
    (doseq [changed [nil (assoc permit :access/allowed-labels #{:fixture/public})
                     (assoc permit :access/policy-revision "fixture-policy-2")
                     (assoc permit :access/at f/expiry)
                     (assoc permit :access/at (.minusSeconds f/now 1))
                     (assoc-in permit [:access/request :access/reader-id] (random-uuid))]]
      (reset! current permit)
      (let [bound (assoc (ports f) :authorize! (fn [_] @current)
                         :read-acceptance! (fn [_] (reset! current changed) acceptance))]
        (is (denied? (accepted/read! store bound request)))))))

(deftest ^{:stratum 1} unavailable-authority-and-confirmation-refuse-release-test
  (let [store (artifact/memory-publication-storage) {:keys [request] :as f} (fixture store)
        unavailable (fn [_] (throw (java.io.IOException. "synthetic unavailable")))]
    (doseq [port [:authorize! :read-acceptance!]]
      (let [answer (accepted/read! store (assoc (ports f) port unavailable) request)]
        (is (= :unavailable (:anomaly/type answer)))
        (is (nil? (:accepted/artifact answer)))))))

(deftest ^{:stratum 1} changed-source-with-identical-payload-invalidates-approval-test
  (let [old (artifact/memory-publication-storage) changed (artifact/memory-publication-storage)
        {:keys [request digest] :as previously-approved} (fixture old)
        context (assoc-in (f/context request) [:candidate/inputs 0 :input/sha256]
                          (artifact/content-digest "different synthetic source"))
        replacement (artifact/publish-candidate! changed context f/canary)]
    (is (not= digest (artifact/content-digest replacement)))
    (is (denied? (accepted/read! changed (ports previously-approved) request)))))
