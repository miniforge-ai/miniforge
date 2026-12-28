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
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.orders-test :as sample]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io File)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} plan {:data sample/recipe :pins (sample/pins)})

(defn- ^{:stratum 0} refusing [backend]
  (reify
    store/ReplaceEntry
    (replace-entry! [_ _ _ _] (anomaly/anomaly :fault "Fixture store unavailable" {}))
    store/LedgerStore
    (read-entry [_ k] (store/read-entry backend k))
    (write-entry! [_ _ _ _] (anomaly/anomaly :fault "Fixture store unavailable" {}))
    (entries [_] (store/entries backend))))

(defn- ^{:stratum 0} with-storage [f]
  (let [root (.toFile (Files/createTempDirectory "orders-" (make-array FileAttribute 0)))]
    (try
      (f #(ledger/file-ledger (str root "/" %)) #(File. ^File root ^String %))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(defrecord ^{:stratum 0} Scope [tenant environment fingerprint])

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
    (fn [raw _]
      (let [pins (into {} (for [name ["source" "clone"]] [name (store/store-identity! (raw name) true)]))
            open #(ledger/pin-store (raw %) (pins %))
            binding-b (assoc binding-a :environment (random-uuid))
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
  (doseq [path [[] [:scope] [:rows] [:rows :customers 0] [:rows :orders 0] [:future]]]
    (let [db (ledger/memory-ledger)
          _ (data/seed-orders! db binding-a plan)
          {:ledger/keys [key entry revision]} (first (store/entries db))
          bad (sorted-map "x" 1 "y" 2 "z" 3)
          damaged (if (seq path) (assoc-in entry path bad) bad)]
      (is (= 2 (:ledger/revision (store/write-entry! db key revision damaged))))
      (is (= :conflict (:anomaly/type (data/outstanding-orders db binding-a))))
      (is (= :conflict (:anomaly/type (data/pay-order! db binding-a 4281 2))))
      (is (= :conflict (:anomaly/type (data/reset-orders! db binding-a plan 2))))
      (is (= damaged (:ledger/entry (store/read-entry db key))))))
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

(deftest ^{:stratum 2} preserve-ordered-records-through-payment
  (let [db (ledger/memory-ledger)
        _ (data/seed-orders! db binding-a plan)
        {:ledger/keys [key entry revision]} (first (store/entries db))
        ordered #(into (sorted-map) %)
        row (-> entry (update :scope ordered) (update :rows ordered) (update-in [:rows :orders 0] ordered) ordered)]
    (is (= 2 (:ledger/revision (store/write-entry! db key revision row))))
    (is (= 4281 (get-in (data/outstanding-orders db binding-a) [:orders 0 :order])))
    (is (= 3 (:ledger/revision (data/pay-order! db binding-a 4281 2))))
    (is (= {:revision 3 :orders []} (data/outstanding-orders db binding-a)))
    (is (= 4 (:ledger/revision (data/reset-orders! db binding-a plan 3))))))

(deftest ^{:stratum 2} changed-fingerprint-after-payment
  (let [db (ledger/memory-ledger)
        seeded (data/seed-orders! db binding-a plan)
        paid (data/pay-order! db binding-a 4281 (:ledger/revision seeded))]
    (is (string? (:fingerprint paid)))
    (is (not= (:fingerprint seeded) (:fingerprint paid)))
    (is (anomaly/anomaly? (data/pay-order! db binding-a 4281 (:ledger/revision paid))))))

(deftest ^{:stratum 2} invalid-requests-never-touch-storage
  (let [calls (atom 0)
        db (reify
             store/ReplaceEntry
             (replace-entry! [_ _ _ _] (swap! calls inc) {:ledger/revision 2})
             store/LedgerStore
             (read-entry [_ _] (swap! calls inc) store/absent)
             (write-entry! [_ _ _ _] (swap! calls inc) {:ledger/revision 2})
             (entries [_] (swap! calls inc) []))]
    (doseq [bad [nil (dissoc binding-a :tenant) (assoc binding-a :environment "name")]]
      (is (anomaly/anomaly? (data/outstanding-orders db bad)))
      (is (anomaly/anomaly? (data/reset-orders! db bad plan 1)))
      (is (anomaly/anomaly? (data/pay-order! db bad 4281 1))))
    (is (anomaly/anomaly? (data/reset-orders! db binding-a plan 0)))
    (is (anomaly/anomaly? (data/pay-order! db binding-a "4281" 1)))
    (is (anomaly/anomaly? (data/pay-order! db binding-a 4281 nil)))
    (is (zero? @calls))
    (is (anomaly/anomaly? (data/outstanding-orders nil binding-a)))
    (is (anomaly/anomaly? (data/orders-baseline {:data {:kind :empty} :pins nil})))))

(deftest ^{:stratum 2} require-confirmation-before-recovery
  (let [db (ledger/memory-ledger)
        calls (atom 0)
        confirmations (atom 0)
        uncertain (reify
                    store/LedgerStore
                    (read-entry [_ k] (store/read-entry db k))
                    (entries [_] (store/entries db))
                    (write-entry! [_ _ _ _] (swap! calls inc) {:ledger/revision 2})
                    store/ReplaceEntry
                    (replace-entry! [_ _ _ _] (swap! calls inc) {:ledger/revision 2})
                    store/DurableLedger
                    (durable? [_] true)
                    store/ConfirmEntry
                    (confirm-entry! [_ _ _]
                      (swap! confirmations inc)
                      (anomaly/anomaly :unavailable "Storage unavailable" {})))]
    (is (= 1 (:ledger/revision (data/seed-orders! db binding-a plan))))
    (doseq [other [(assoc binding-a :tenant (random-uuid))
                   (assoc binding-a :environment (random-uuid))
                   (assoc binding-a :fingerprint (apply str (repeat 64 "a")))]]
      (is (= :conflict (:anomaly/type (data/outstanding-orders uncertain other)))))
    (is (= :conflict (:anomaly/type (data/reset-orders! uncertain binding-a (update-in plan [:data :seed] inc) 1))))
    (is (= :conflict (:anomaly/type (data/pay-order! uncertain binding-a 4281 2))))
    (is (= :conflict (:anomaly/type (data/reset-orders! uncertain binding-a plan 2))))
    (is (zero? @confirmations))
    (is (= :unavailable (:anomaly/type (data/outstanding-orders uncertain binding-a))))
    (is (anomaly/anomaly? (data/reset-orders! uncertain binding-a plan 1)))
    (is (anomaly/anomaly? (data/pay-order! uncertain binding-a 4281 1)))
    (is (= 3 @confirmations))
    (is (zero? @calls))))

(deftest ^{:stratum 2} payment-wins-between-reset-read-and-write
  (let [db (ledger/memory-ledger)
        once (atom 0)
        contested (reify
                    store/LedgerStore
                    (entries [_] (store/entries db))
                    (read-entry [_ k] (store/read-entry db k))
                    (write-entry! [_ k revision entry] (store/write-entry! db k revision entry))
                    store/ReplaceEntry
                    (replace-entry! [_ k expected entry]
                      (when (= 1 (swap! once inc))
                        (is (= 2 (:ledger/revision (data/pay-order! db binding-a 4281 1)))))
                      (store/replace-entry! db k expected entry)))]
    (is (= 1 (:ledger/revision (data/seed-orders! db binding-a plan))))
    (is (= :anomalies.agent-environment/ledger-conflict
           (anomaly/subtype (data/reset-orders! contested binding-a plan 1))))
    (is (= 1 @once))
    (is (= {:revision 2 :orders []} (data/outstanding-orders db binding-a)))))

(deftest ^{:stratum 2} reject-non-data-scope
  (let [calls (atom 0)
        db (reify
             store/ReplaceEntry
             (replace-entry! [_ _ _ _] (swap! calls inc) {:ledger/revision 2})
             store/LedgerStore
             (entries [_] [])
             (read-entry [_ _] (swap! calls inc) store/absent)
             (write-entry! [_ _ _ _] (swap! calls inc) {:ledger/revision 1}))]
    (doseq [bad [(map->Scope binding-a) (update binding-a :fingerprint #(StringBuilder. ^String %))]]
      (is (= :invalid-input (:anomaly/type (data/seed-orders! db bad plan))))
      (is (= :invalid-input (:anomaly/type (data/outstanding-orders db bad)))))
    (is (zero? @calls))))

(deftest ^{:stratum 2} replacement-between-confirmation-and-write
  (doseq [act [#(data/pay-order! % binding-a 4281 1)
               #(data/reset-orders! % binding-a plan 1)]]
    (with-storage
      (fn [open path]
        (let [db (open "first")
              foreign (open "second")
              scope (assoc binding-a :environment (random-uuid))
              changing (reify
                         store/LedgerStore
                         (entries [_] (store/entries db))
                         (read-entry [_ k] (store/read-entry db k))
                         (write-entry! [_ k rev entry] (store/write-entry! db k rev entry))
                         store/ReplaceEntry
                         (replace-entry! [_ k expected entry] (store/replace-entry! db k expected entry))
                         store/ConfirmEntry
                         (confirm-entry! [_ k row]
                           (let [result (store/confirm-entry! db k row)]
                             (is (.renameTo ^File (path "first") (path "saved")))
                             (is (.renameTo ^File (path "second") (path "first")))
                             result)))]
          (is (= 1 (:ledger/revision (data/seed-orders! db binding-a plan))))
          (is (= 1 (:ledger/revision (data/seed-orders! foreign scope plan))))
          (let [before (store/entries foreign)]
            (is (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype (act changing))))
            (is (= before (store/entries db)))))))))

(deftest ^{:stratum 2} unsupported-pinned-journal-cannot-be-seeded
  (let [root (.toFile (Files/createTempDirectory "order-journal-" (make-array FileAttribute 0)))]
    (try
      (let [journal (ledger/journal-ledger (str root))
            pin (store/store-identity! journal true)
            pinned (ledger/pin-store journal pin)]
        (is (ledger/durable? pinned))
        (is (= :invalid-input (:anomaly/type (data/seed-orders! pinned binding-a plan))))
        (is (empty? (store/entries journal))))
      (finally (doseq [file (reverse (file-seq root))] (Files/delete (.toPath file)))))))

(deftest ^{:stratum 2} distinguish-invalid-orders-inputs
  (let [db (ledger/memory-ledger)
        bad (sorted-map "x" 1)
        invalid [(data/orders-baseline (assoc plan :pins (sorted-map "x" {})))
                 (data/seed-orders! db (dissoc binding-a :tenant) plan)
                 (data/pay-order! db binding-a 4281 nil)
                 (data/seed-orders! nil binding-a plan)]]
    (is (every? #(= :invalid-input (:anomaly/type %)) invalid))
    (is (apply distinct? (map :anomaly/message invalid)))
    (is (anomaly/anomaly? (data/orders-baseline bad)))
    (is (anomaly/anomaly? (data/orders-baseline (assoc plan :data bad))))
    (is (anomaly/anomaly? (data/outstanding-orders db bad)))
    (is (= (data/orders-baseline plan) (data/orders-baseline (update plan :pins #(into (sorted-map) %)))))))

(deftest ^{:stratum 2} reopen-after-failed-publication
  (with-storage
    (fn [open _]
      (let [pin (store/store-identity! (open "orders") true)
            db #(ledger/pin-store (open "orders") pin)
            publish durability/publish-bytes!
            fail! (fn [action]
                    (let [calls (atom 0)]
                      (with-redefs [durability/publish-bytes!
                                    (fn [file content move!]
                                      (let [result (publish file content move!)]
                                        (if (= 1 (swap! calls inc))
                                          (do (is (not (anomaly/anomaly? result)))
                                              (anomaly/anomaly :unavailable "Force failed" {}))
                                          result)))]
                        (is (= :anomalies.agent-environment/ledger-unavailable (anomaly/subtype (action)))))
                      (is (pos? @calls))))]
        (fail! #(data/seed-orders! (db) binding-a plan))
        (is (= [] (store/entries (db))))
        (is (= 1 (:ledger/revision (data/seed-orders! (db) binding-a plan))))
        (is (= 2 (:ledger/revision (data/pay-order! (db) binding-a 4281 1))))
        (fail! #(data/reset-orders! (db) binding-a plan 2))
        (is (= {:revision 2 :orders []} (data/outstanding-orders (db) binding-a)))))))
