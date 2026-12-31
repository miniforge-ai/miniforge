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
(ns ai.miniforge.sandbox-http.verification-store
  "API surface class 1. Keep a single signed baseline verification under protected custody."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [ai.miniforge.sandbox-http.orders-shape :as shape]
   [ai.miniforge.sandbox-http.response :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} valid? [{:keys [ticket verifier grant pod baseline] :as statement}]
  (and (response/plain? statement) (= #{:ticket :verifier :grant :pod :baseline} (set (keys statement)))
       (response/plain? ticket) (uuid? (:tenant ticket)) (uuid? (:operation ticket))
       (uuid? verifier) (uuid? grant) (string? pod) (= 36 (count pod)) (= pod (str (parse-uuid pod)))
       (response/plain? baseline) (= 1 (:ledger/revision baseline)) (= #{:ledger/revision :fingerprint} (set (keys baseline)))
       (shape/digest? (:fingerprint baseline))))

(defn- ^{:stratum 0} signed [{:keys [expected custody]} key record]
  (let [signature (signing/sign custody [expected key 1 record])]
    (when (and (response/plain? signature) (not (anomaly/anomaly? signature)))
      {:record record :signature signature})))

(defn- ^{:stratum 0} original [{:keys [expected custody]} key statement row]
  (let [{:keys [record signature] :as entry} (:ledger/entry row)]
    (when (and (= 1 (:ledger/revision row)) (response/plain? entry) (= #{:record :signature} (set (keys entry)))
               (response/plain? record) (uuid? (:evidence record))
               (= (assoc statement :evidence (:evidence record) :status :passed) record)
               (signing/signed? custody [expected key 1 record] signature))
      record)))

(defn- ^{:stratum 0} confirm-live! [db key row record attest! statement]
  (when (and (= (:evidence record) (attest! statement (:evidence record)))
             (= row (store/confirm-entry! db key row)))
    record))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create! [db key config statement evidence]
  (let [record (assoc statement :evidence evidence :status :passed)
        entry (signed config key record)]
    (when (and entry (= {:ledger/revision 1} (store/write-entry! db key nil entry)))
      {:ledger/revision 1 :ledger/entry entry})))

(defn- ^{:stratum 1} prior! [db key config statement row]
  (when-let [retained (original config key statement row)]
    (when (= row (store/confirm-entry! db key row))
      retained)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} seal!
  "Call only with a verified internal statement. Attest must check a fresh
   independent inventory and confirm the stable private evidence reference.
   A missing prior result after observation must never allocate a replacement."
  [{:keys [directory expected custody attest!] :as config} statement create?]
  (when (and (not (.isInterrupted (Thread/currentThread))) (boolean? create?)
             (fn? attest!) (satisfies? protocol/KeyCustody custody)
             (string? directory) (.isAbsolute (java.io.File. ^String directory))
             (response/plain? expected) (= :file (:ledger/kind expected))
             (response/plain? statement) (valid? statement))
    (let [{:keys [tenant operation]} (:ticket statement)
          key [:sandbox/verification-v1 tenant operation]
          db (ledger/pin-store (ledger/file-ledger directory) expected)
          row (when (ledger/durable? db) (store/read-entry db key))]
      (if-let [old (prior! db key config statement row)]
        (confirm-live! db key row old attest! statement)
        (when (and create? (= store/absent row))
          (let [evidence (attest! statement nil)]
            (when (uuid? evidence)
              (prior! db key config statement (create! db key config statement evidence)))))))))

(comment (original nil nil {} {}))
