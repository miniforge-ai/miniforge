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
(ns ai.miniforge.sandbox-http.session-registry
  "API surface class 1. One registered session per protected installation."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-http.local-session :as session]
   [ai.miniforge.sandbox-http.response :as response])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} open! [{:keys [registry registration fence]}]
  (let [{:keys [directory expected]} (when (response/plain? registry) registry)
        ready (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
                   (not (.isInterrupted (Thread/currentThread))) (uuid? registration)
                   (string? directory) (.isAbsolute (java.io.File. ^String directory))
                   (response/plain? expected) (= :file (:ledger/kind expected)))
        db (when ready (ledger/pin-store (ledger/file-ledger directory) expected))]
    (when (and (satisfies? store/ConfirmEntry db) (ledger/durable? db))
      {:db db :expected expected :key [:sandbox/session-registration-v1 registration]})))

(defn- ^{:stratum 0} confirmed! [{:keys [db expected key]} custody]
  (let [row (when db (store/read-entry db key))
        {:ledger/keys [revision entry]} row
        {:keys [record signature]} (when (response/plain? entry) entry)]
    (when (and (#{1 2} revision) (response/plain? record) (uuid? (:session record))
               (= entry {:record record :signature signature})
               (signing/signed? custody [expected key revision record] signature)
               (= row (store/confirm-entry! db key row)))
      row)))

(defn- ^{:stratum 0} signed [custody {:keys [expected key]} revision record]
  (let [statement [expected key revision record]
        signature (signing/sign custody statement)]
    (when (and (response/plain? signature) (signing/signed? custody statement signature))
      {:signature signature :record record})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} active! [{:keys [custody] :as ports}]
  (let [row (confirmed! (open! ports) custody)]
    (when (= 1 (:ledger/revision row)) (get-in row [:ledger/entry :record]))))

(defn- ^{:stratum 1} register! [custody {:keys [db key] :as registry} record]
  (let [entry (signed custody registry 1 record)]
    (when (and entry (= {:ledger/revision 1} (store/write-entry! db key nil entry))
               (= {:ledger/revision 1 :ledger/entry entry} (confirmed! registry custody)))
      (:session record))))

(defn ^{:stratum 1} withdraw!
  "After separate revocation authority, withdraw only the selected session
   under its service fence. Retain the second revision permanently. No
   access to the operator credential or live lease is required."
  [{:keys [custody] :as ports} id]
  (let [{:keys [db key] :as registry} (open! ports)
        row (confirmed! registry custody)
        matched (and (uuid? id) (= id (get-in row [:ledger/entry :record :session])))
        marker (when (and matched (= 1 (:ledger/revision row))) (signed custody registry 2 {:session id}))]
    (cond
      (not matched) nil
      (= 2 (:ledger/revision row)) true
      (and marker (= {:ledger/revision 2} (store/replace-entry! db key row marker))
           (= {:ledger/revision 2 :ledger/entry marker} (confirmed! registry custody))) true)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Call once after explicit enrollment approval. Supply protected signing
   custody, pinned file registry and a reserved registration UUID. Recover
   an uncertain result through installation! using that same registration."
  [{:keys [custody] :as ports} expires-at]
  (let [{:keys [db key] :as registry} (open! ports)
        unused? (and db (= store/absent (store/read-entry db key)))]
    (some->> (when unused? (session/issue! ports expires-at)) (register! custody registry))))

(defn ^{:stratum 2} installation!
  "Under the service fence, reopen the original signed record. Require
   both fresh external authority and a live registration at dispatch."
  [{:keys [current?] :as ports}]
  (let [record (active! ports)
        live? (fn [item] (and (true? (current? item)) (= item (active! ports))))]
    (when (and record (fn? current?))
      (session/installation! (assoc ports :current? live?) record))))

(defn ^{:stratum 2} session-until!
  "Under the service fence return the signed expiry for this live session.
   Reopen the installed credential and require current external authority."
  [ports id]
  (let [record (when (uuid? id) (active! ports))
        installed (when (and record (= id (:session record)) (fn? (:current? ports)))
                    (session/installation! (assoc ports :routes {}) record))]
    (when (and installed (true? ((:current? installed) (:owner installed))) (= record (active! ports)))
      (:expires-at record))))

(comment (open! {}))
