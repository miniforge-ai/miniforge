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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} controller [claims]
  (merge (select-keys claims [:tenant/id :authority/root-id])
         {:issuer "test" :store (stores/file-ledger *directory*) :custody (signing/memory-custody)
          :ledger {:durable? stores/durable? :read-entry ledger/read-entry :write-entry! ledger/write-entry!}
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
    (doseq [field [:durable? :read-entry :write-entry!]]
      (is (nil? (registration/register! (update c :ledger dissoc field) claims))))
    (is (nil? (registration/register! (assoc-in c [:ledger :durable?] (constantly {:error :unavailable})) claims)))
    (is (some? (registration/register! c claims)))))

(use-fixtures :each isolated)

(comment (controller (sample/example)))
