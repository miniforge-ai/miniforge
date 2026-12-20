;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.registration-test
  (:require [ai.miniforge.ledger-store.interface :as stores]
            [ai.miniforge.ledger-store.interface.protocol :as ledger]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.registration :as registration]
            [ai.miniforge.workflow-identity.schema-test :as sample]
            [clojure.test :refer [deftest is use-fixtures]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :dynamic true} *directory* nil)

(defn ^{:stratum 0} isolated [f]
  (let [dir (.toFile (Files/createTempDirectory "identity-ledger" (make-array FileAttribute 0)))]
    (binding [*directory* dir]
      (try (f)
           (finally (doseq [^java.io.File item (reverse (file-seq dir))] (.delete item)))))))

(defn- ^{:stratum 0} faulty-ledger [fault]
  {:write-entry! (fn [store k revision entry]
                   (cond
                     (nil? revision) (ledger/write-entry! store k revision entry)
                     (= :refused fault) nil
                     :else (let [ack (ledger/write-entry! store k revision entry)]
                             (when-not (= :lost-ack fault) ack))))
   :read-entry (fn [store k]
                 (let [readback (ledger/read-entry store k)]
                   (case fault
                     :unavailable nil
                     :mismatch (assoc-in readback [:ledger/entry :identity/digest] "changed")
                     readback)))})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} controller [claims]
  (merge (select-keys claims [:tenant/id :authority/root-id])
         {:issuer "test" :store (stores/file-ledger *directory*) :custody (signing/memory-custody)
          :ledger {:one-based-contiguous? (constantly true)
                   :durable? stores/durable? :read-entry ledger/read-entry :write-entry! ledger/write-entry!}
          :qualified-target? (constantly true)
          :authorize? (fn [action _ _ actor] (= action actor))}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} only-one-registration-survives-restart
  (let [claims (sample/example)
        id (:workflow/id claims)
        c (controller claims)
        start (promise)
        tasks (mapv (fn [_] (future @start (registration/register! c claims))) (range 4))
        _ (deliver start true)
        results (filterv some? (mapv deref tasks))
        reopened (assoc c :store (stores/file-ledger *directory*))]
    (is (= 1 (count results)))
    (is (= (first results) (registration/lookup reopened id)))
    (is (nil? (registration/register! reopened claims)))
    (is (nil? (registration/lookup (assoc reopened :tenant/id (random-uuid)) id)))
    (is (nil? (registration/lookup (assoc reopened :custody (signing/memory-custody)) id)))
    (is (= 3 (:ledger/revision (ledger/write-entry! (:store c) [:workflow/identity id] 2 (first results)))))
    (is (nil? (registration/lookup reopened id)))))

(deftest ^{:stratum 2} refuse-unqualified-or-interrupted-admission
  (let [claims (sample/example)
        c (controller claims)]
    (is (nil? (registration/register! (dissoc c :qualified-target?) claims)))
    (is (nil? (registration/register! (assoc c :store (stores/memory-ledger)) claims)))
    (is (nil? (registration/register! (assoc c :custody :unavailable) claims)))
    (is (nil? (registration/lookup c (:workflow/id claims))))
    (is (nil? (registration/register! c claims)))))

(deftest ^{:stratum 2} registration-requires-a-complete-trusted-store-port
  (let [claims (sample/example)
        c (controller claims)]
    (doseq [field [:durable? :one-based-contiguous? :read-entry :write-entry!]]
      (is (nil? (registration/register! (update c :ledger dissoc field) claims))))
    (is (nil? (registration/register! (assoc-in c [:ledger :durable?] (constantly {:error :unavailable})) claims)))
    (is (some? (registration/register! c claims)))))

(deftest ^{:stratum 2} refuse-unsupported-revisions-before-reserving
  (let [claims (sample/example)
        c (controller claims)
        writes (atom 0)]
    (doseq [qualification [false nil {:error :unknown}]]
      (let [port {:one-based-contiguous? (constantly qualification)
                  :write-entry! (fn [& _] (swap! writes inc) {:ledger/revision 10})}]
        (is (nil? (registration/register! (update c :ledger merge port) claims)))))
    (is (zero? @writes))
    (is (some? (registration/register! c claims)))))

(deftest ^{:stratum 2} uncertain-publication-never-reissues
  (doseq [fault [:refused :lost-ack :unavailable :mismatch]]
    (let [claims (sample/example)
          c (controller claims)
          faulty (update c :ledger merge (faulty-ledger fault))]
      (is (nil? (registration/register! faulty claims)) (name fault))
      (let [reopened (assoc c :store (stores/file-ledger *directory*))
            retained (registration/lookup reopened (:workflow/id claims))]
        (is (= (if (= :refused fault) nil claims) (:identity/claims retained)) (name fault))
        (is (nil? (registration/register! reopened claims)) (name fault))))))

(use-fixtures :each isolated)

(comment (controller (sample/example)))
