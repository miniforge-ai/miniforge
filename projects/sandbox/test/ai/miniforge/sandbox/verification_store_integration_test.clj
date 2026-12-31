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
(ns ai.miniforge.sandbox.verification-store-integration-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-http.verification-store :as verification]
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

(defn- ^{:stratum 0} private-store [root name]
  (let [directory (str (.resolve root name))
        db (ledger/file-ledger directory)]
    {:directory directory :expected (store/store-identity! db true)}))

(defn- ^{:stratum 0} statement []
  {:ticket {:tenant (random-uuid) :operation (random-uuid)}
   :grant (random-uuid) :verifier (random-uuid) :pod (str (random-uuid))
   :baseline {:ledger/revision 1 :fingerprint (apply str (repeat 64 "a"))}})

(defn- ^{:stratum 0} reject! [installation proof]
  (doseq [k [:ticket :baseline :grant :pod :verifier]]
    (is (nil? (verification/seal! installation (dissoc proof k) true))))
  (doseq [k [:grant :verifier]]
    (is (nil? (verification/seal! installation (assoc proof k (random-uuid)) true))))
  (doseq [k [:evidence :status :extra]]
    (is (nil? (verification/seal! installation (assoc proof k :unexpected) true))))
  (is (nil? (verification/seal! (assoc installation :custody (signing/memory-custody)) proof true))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [root]
  (let [proof (statement)
        evidence (random-uuid)
        record (assoc proof :evidence evidence :status :passed)
        calls (atom [])
        attest! (fn [s id] (swap! calls conj id) (when (= proof s) evidence))
        config {:custody (signing/memory-custody) :attest! attest!}
        original (merge config (private-store root "original"))
        other (merge config (private-store root "other"))
        db (ledger/file-ledger (:directory original))
        {:keys [tenant operation]} (:ticket proof)
        k [:sandbox/verification-v1 tenant operation]]
    (is (nil? (verification/seal! original proof false)))
    (is (nil? (verification/seal! (assoc original :expected (:expected other)) proof true)))
    (is (nil? (verification/seal! original (assoc-in proof [:baseline :fingerprint] "") true)))
    (is (nil? (verification/seal! original (assoc-in proof [:baseline :ledger/revision] 2) true)))
    (is (nil? (verification/seal! original (assoc proof :evidence evidence) true)))
    (is (empty? @calls))
    (is (= record (verification/seal! original proof true)))
    (is (= [nil] @calls))
    (is (= record (verification/seal! original proof true)))
    (is (= record (verification/seal! original proof false)))
    (is (= [nil evidence evidence] @calls))
    (reject! original proof)
    (doseq [answer [nil (random-uuid)]]
      (is (nil? (verification/seal! (assoc original :attest! (constantly answer)) proof true))))
    (let [{entry :ledger/entry :as row} (store/read-entry db k)]
      (is (= {:ledger/revision 1} (store/write-entry! (ledger/file-ledger (:directory other)) k nil entry)))
      (is (nil? (verification/seal! other proof false)))
      (is (= [nil evidence evidence] @calls))
      (is (= {:ledger/revision 2} (store/replace-entry! db k row entry)))
      (is (nil? (verification/seal! original proof true))))))

(defn- ^{:stratum 1} lost-confirmation! [root]
  (doseq [fault [:changed :unavailable]]
    (let [proof (statement)
          evidence (random-uuid)
          calls (atom [])
          config (assoc (private-store root (name fault))
                        :custody (signing/memory-custody)
                        :attest! (fn [_ id] (swap! calls conj id) evidence))]
      (with-redefs [ledger/pin-store (partial fail-confirm ledger/pin-store fault)]
        (is (nil? (verification/seal! config proof true)))
        (is (nil? (verification/seal! config proof false))))
      (is (= [nil] @calls))
      (is (= evidence (:evidence (verification/seal! config proof false))))
      (is (= [nil evidence] @calls)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-original-verification
  (let [root (.toRealPath (Files/createTempDirectory "seal-" (make-array FileAttribute 0)) (make-array LinkOption 0))]
    (try
      (exercise! root)
      (lost-confirmation! root)
      (finally
        (doseq [file (reverse (file-seq (.toFile root)))] (Files/delete (.toPath file)))))))

(comment (test-original-verification))
