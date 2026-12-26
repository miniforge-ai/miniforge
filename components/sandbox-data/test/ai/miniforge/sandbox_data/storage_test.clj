;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.sandbox-data.storage-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.orders-test :as sample]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} plan {:data sample/recipe :pins (sample/pins)})

(defn- ^{:stratum 0} refusing [backend]
  (reify store/LedgerStore
    (read-entry [_ k] (store/read-entry backend k))
    (write-entry! [_ _ _ _] (anomaly/anomaly :fault "Fixture store unavailable" {}))
    (entries [_] (store/entries backend))))

(defn- ^{:stratum 0} with-storage [f]
  (let [root (.toFile (Files/createTempDirectory "orders-" (make-array FileAttribute 0)))]
    (try
      (f #(ledger/file-ledger (str root "/" %)))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} binding-a
  {:tenant (random-uuid) :environment (random-uuid) :fingerprint (:fingerprint (data/orders-baseline plan))})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reject-before-publishing
  (let [db (ledger/memory-ledger)]
    (doseq [bad [nil (dissoc binding-a :tenant) (assoc binding-a :environment "name")
                 (assoc binding-a :fingerprint nil)]]
      (is (anomaly/anomaly? (data/seed-orders! db bad plan))))
    (is (anomaly/anomaly? (data/seed-orders! db binding-a (assoc plan :pins {}))))
    (is (anomaly/anomaly? (data/seed-orders! (refusing db) binding-a plan)))
    (is (anomaly/anomaly? (data/reset-orders! db binding-a plan nil)))
    (is (anomaly/anomaly? (data/outstanding-orders db binding-a)))
    (is (empty? (store/entries db)))))

(deftest ^{:stratum 2} bind-revision-and-baseline
  (let [db (ledger/memory-ledger)
        binding-b (assoc binding-a :environment (random-uuid))
        {rev :ledger/revision} (data/seed-orders! db binding-a plan)
        different (update-in plan [:data :seed] inc)]
    (doseq [bad [binding-b (assoc binding-a :tenant (random-uuid))
                 (assoc binding-a :fingerprint (apply str (repeat 64 "b")))]]
      (is (anomaly/anomaly? (data/outstanding-orders db bad)))
      (is (anomaly/anomaly? (data/reset-orders! db bad plan rev)))
      (is (anomaly/anomaly? (data/pay-order! db bad 4281 rev))))
    (is (anomaly/anomaly? (data/seed-orders! db binding-b plan)))
    (is (anomaly/anomaly? (data/reset-orders! db binding-a different rev)))
    (is (anomaly/anomaly? (data/pay-order! db binding-a 4282 rev)))
    (is (= rev (:revision (data/outstanding-orders db binding-a))))))

(deftest ^{:stratum 2} independent-read-after-restart
  (with-storage
    (fn [open]
      (let [binding-b (assoc binding-a :environment (random-uuid))
            a (data/seed-orders! (open "source") binding-a plan)
            b (data/seed-orders! (open "clone") binding-b plan)
            read-source #(data/outstanding-orders (open "source") binding-a)
            read-clone #(data/outstanding-orders (open "clone") binding-b)
            expected [{:order 4281 :customer "Example" :due "2025-12-31T00:00:00Z"}]]
        (is (= (:fingerprint (data/orders-baseline plan)) (:fingerprint a) (:fingerprint b)))
        (is (= expected (:orders (read-source)) (:orders (read-clone))))
        (let [paid (data/pay-order! (open "clone") binding-b 4281 (:ledger/revision b))
              rev (:ledger/revision paid)]
          (is (pos-int? rev))
          (is (= [] (:orders (read-clone))))
          (is (= expected (:orders (read-source))))
          (is (anomaly/anomaly? (data/reset-orders! (open "clone") binding-b plan (:ledger/revision b))))
          (is (anomaly/anomaly? (data/reset-orders! (refusing (open "clone")) binding-b plan rev)))
          (is (= [] (:orders (read-clone))))
          (is (= (:fingerprint a) (:fingerprint (data/reset-orders! (open "clone") binding-b plan rev))))
          (is (= expected (:orders (read-clone))))
          (is (= (:ledger/revision a) (:revision (read-source)))))))))

(deftest ^{:stratum 2} refuse-an-invalid-read
  (doseq [edit [#(assoc-in % [:orders 0 :customer] 2)
                #(assoc-in % [:orders 0 :due] (random-uuid))
                #(assoc-in % [:orders 0 :paid] 1)
                #(assoc-in % [:customers 0 :name] (Object.))
                #(dissoc % :orders)]]
    (let [db (ledger/memory-ledger)
          _ (data/seed-orders! db binding-a plan)
          {:ledger/keys [key entry revision]} (first (store/entries db))]
      (is (= 2 (:ledger/revision (store/write-entry! db key revision (update entry :rows edit)))))
      (is (anomaly/anomaly? (data/outstanding-orders db binding-a))))))

(deftest ^{:stratum 2} changed-fingerprint-after-payment
  (let [db (ledger/memory-ledger)
        seeded (data/seed-orders! db binding-a plan)
        paid (data/pay-order! db binding-a 4281 (:ledger/revision seeded))]
    (is (string? (:fingerprint paid)))
    (is (not= (:fingerprint seeded) (:fingerprint paid)))
    (is (anomaly/anomaly? (data/pay-order! db binding-a 4281 (:ledger/revision paid))))))
