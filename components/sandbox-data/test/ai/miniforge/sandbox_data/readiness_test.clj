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
(ns ai.miniforge.sandbox-data.readiness-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.orders-test :as sample]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} plan {:data sample/recipe :pins (sample/pins)})

(def ^{:stratum 0} subject {:tenant (random-uuid) :environment (random-uuid)})

(def ^{:stratum 0} joined [{:order 4281 :customer "Example" :due "2025-12-31T00:00:00Z"}])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} scope
  (assoc subject :fingerprint (:fingerprint (data/orders-baseline plan))))

(defn- ^{:stratum 1} answer [challenge]
  (merge subject {:challenge challenge :revision 1 :orders joined}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} require-an-independent-matching-read
  (let [db (ledger/memory-ledger)
        written (data/seed-orders! db scope plan)
        verify #(data/verify-orders! db scope plan 1 %)
        prior (atom nil)]
    (doseq [bad [(constantly nil) (constantly {:token "private"}) (constantly (sorted-map "a" 1))
                 #(dissoc (answer %) :challenge) #(assoc (answer %) :token "private")
                 #(assoc (answer %) :environment (random-uuid)) #(assoc (answer %) :tenant (random-uuid))
                 #(assoc (answer %) :revision 2) #(assoc (answer %) :orders [])
                 #(assoc (answer %) :orders (concat joined joined))
                 #(assoc-in (answer %) [:orders 0 :order] 4282)
                 #(assoc-in (answer %) [:orders 0 :customer] "Unknown")
                 #(assoc-in (answer %) [:orders 0 :due] "tomorrow")
                 #(assoc-in (answer %) [:orders 0] (sorted-map "bad" "answer"))]]
      (is (= [:conflict {}] ((juxt :anomaly/type :anomaly/data) (verify bad)))))
    (is (= written (verify #(reset! prior (answer %)))))
    (is (anomaly/anomaly? (verify (constantly @prior))))
    (is (= written (verify answer)))))

(deftest ^{:stratum 2} withhold-readiness-across-payment-and-reset
  (let [db (ledger/memory-ledger)
        calls (atom 0)
        read! (fn [nonce] (swap! calls inc) (answer nonce))
        verify #(data/verify-orders! db scope plan % read!)]
    (is (anomaly/anomaly? (verify 1)))
    (is (= 1 (:ledger/revision (data/seed-orders! db scope plan))))
    (is (anomaly/anomaly? (verify 2)))
    (is (anomaly/anomaly? (data/verify-orders! db scope (assoc plan :pins {}) 1 read!)))
    (is (anomaly/anomaly? (data/verify-orders! db (assoc scope :environment (random-uuid)) plan 1 read!)))
    (is (zero? @calls))
    (let [race! (fn [nonce]
                  (is (= 2 (:ledger/revision (data/pay-order! db scope 4281 1))))
                  (answer nonce))]
      (is (anomaly/anomaly? (data/verify-orders! db scope plan 1 race!))))
    (is (anomaly/anomaly? (verify 2)))
    (is (zero? @calls))
    (let [reset-result (data/reset-orders! db scope plan 2)]
      (is (= 3 (:ledger/revision reset-result)))
      (is (anomaly/anomaly? (verify 3)))
      (is (= reset-result (data/verify-orders! db scope plan 3 #(assoc (answer %) :revision 3)))))))

(deftest ^{:stratum 2} verify-the-pinned-profile
  (let [static {:kind :static :fixture :example/orders-v1 :schema-version "1"
                :sha256 (get-in (sample/pins) [:example/orders-v1 :sha256])}]
    (doseq [[recipe orders] [[{:kind :empty} []] [static (assoc-in joined [0 :order] 100)]]]
      (let [db (ledger/memory-ledger)
            selected (assoc plan :data recipe)
            bound (assoc scope :fingerprint (:fingerprint (data/orders-baseline selected)))
            verify #(data/verify-orders! db bound selected 1 %)
            receipt (data/seed-orders! db bound selected)]
        (is (= 1 (:ledger/revision receipt)))
        (is (anomaly/anomaly? (verify answer)))
        (is (anomaly/anomaly? (verify nil)))
        (is (= [:conflict {}] ((juxt :anomaly/type :anomaly/data)
                               (verify (fn [_] (throw (java.io.IOException. "private transport failure")))))))
        (is (= receipt (verify #(assoc (answer %) :orders orders))))
        (is (anomaly/anomaly?
             (verify (fn [nonce]
                       (is (= 2 (:ledger/revision (data/reset-orders! db bound selected 1))))
                       (assoc (answer nonce) :orders orders)))))))))
