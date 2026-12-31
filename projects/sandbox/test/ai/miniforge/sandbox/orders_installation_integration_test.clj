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
(ns ai.miniforge.sandbox.orders-installation-integration-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-http.orders-credential :as credential]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fail-confirm [pin fault db expected]
  (let [backing (pin db expected)]
    (reify
      store/DurableLedger
      (durable? [_] (store/durable? backing))
      store/LedgerStore
      (read-entry [_ k] (store/read-entry backing k))
      (write-entry! [_ k revision entry] (store/write-entry! backing k revision entry))
      (entries [_] (store/entries backing))
      store/ConfirmEntry
      (confirm-entry! [_ _ row]
        (if (= :changed fault)
          (update row :ledger/revision inc)
          (anomaly/anomaly :unavailable "confirmation unavailable" {}))))))

(defn- ^{:stratum 0} private-store [root name custody]
  (let [db (ledger/file-ledger (str (.resolve root name)))]
    {:ledger db :expected (store/store-identity! db true) :custody custody}))

(defn- ^{:stratum 0} copy! [destination k entry]
  (is (= {:ledger/revision 1} (store/write-entry! (:ledger destination) k nil entry))))

(defn- ^{:stratum 0} deny! [db scope]
  (doseq [k [:target :environment :operation :tenant :run]]
    (is (nil? (installation/lookup! db (assoc scope k (random-uuid))))))
  (is (nil? (installation/lookup! db (assoc scope :generation 2))))
  (is (nil? (installation/lookup! (assoc db :custody (signing/memory-custody)) scope))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recover! [root credentials]
  (let [custody (signing/memory-custody)
        original (private-store root "original" custody)
        other (private-store root "copy" custody)
        scope {:tenant (random-uuid) :environment (random-uuid) :operation (random-uuid)
               :run (random-uuid) :target (random-uuid) :generation 1}
        k [:sandbox/orders-installation-v1 (:tenant scope) (:environment scope)]
        _ (doseq [bad [(dissoc original :custody) (dissoc original :expected) (assoc original :expected (:expected other))]]
            (is (nil? (installation/enroll! bad credentials scope))))
        _ (is (nil? (installation/enroll! original credentials (sorted-map "untrusted" true))))
        pin (installation/enroll! original credentials scope)
        reopened (assoc original :ledger (ledger/file-ledger (str (.resolve root "original"))))
        row (store/read-entry (:ledger reopened) k)]
    (is (string? (:verifier pin)))
    (is (= #{:device :inode :changed :verifier} (set (keys pin))))
    (deny! reopened scope)
    (is (nil? (installation/lookup! (assoc reopened :expected (:expected other)) scope)))
    (copy! other k (:ledger/entry row))
    (is (nil? (installation/lookup! other scope)))
    (is (= pin (installation/lookup! reopened scope)))
    (is (true? (credential/invoke! credentials scope pin string?)))
    (is (nil? (installation/enroll! reopened credentials scope)))
    (Files/delete (.resolve credentials (str (:environment scope) ".orders")))
    (is (nil? (installation/enroll! reopened credentials scope)))
    (is (nil? (credential/invoke! credentials scope pin string?)))
    (is (= {:ledger/revision 2} (store/replace-entry! (:ledger reopened) k row (:ledger/entry row))))
    (is (nil? (installation/lookup! reopened scope)))))

(defn- ^{:stratum 1} lost-confirmation! [root credentials]
  (doseq [fault [:changed :unavailable]]
    (let [db (private-store root (name fault) (signing/memory-custody))
          scope {:tenant (random-uuid) :environment (random-uuid) :operation (random-uuid)
                 :run (random-uuid) :target (random-uuid) :generation 1}
          k [:sandbox/orders-installation-v1 (:tenant scope) (:environment scope)]]
      (with-redefs [ledger/pin-store (partial fail-confirm ledger/pin-store fault)]
        (is (nil? (installation/enroll! db credentials scope)))
        (is (nil? (installation/lookup! db scope))))
      (let [retained (get-in (store/read-entry (:ledger db) k) [:ledger/entry :pin])]
        (is (string? (:verifier retained)))
        (is (nil? (installation/enroll! db credentials scope)))
        (is (= retained (installation/lookup! db scope)))
        (is (true? (credential/invoke! credentials scope retained string?)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-bound-to-one-store-and-allocation
  (let [root (.toRealPath (Files/createTempDirectory "install-" (make-array FileAttribute 0)) (make-array LinkOption 0))
        credentials (Files/createTempDirectory root "pin-" (make-array FileAttribute 0))]
    (try
      (recover! root credentials)
      (lost-confirmation! root credentials)
      (finally
        (doseq [file (reverse (file-seq (.toFile root)))] (Files/delete (.toPath file)))))))

(comment (test-bound-to-one-store-and-allocation))
