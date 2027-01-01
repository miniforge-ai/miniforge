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
(ns ai.miniforge.sandbox-lifecycle.result-store
  "Retain one independent result against the signed action and the original journal."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.action-record :as record]
   [ai.miniforge.sandbox-lifecycle.action-result :as result]
   [ai.miniforge.sandbox-lifecycle.inspection-schema :as schema]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [^ReentrantLock fence]
  (and (.isHeldByCurrentThread fence) (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} state [{:keys [directory expected custody]} journal item]
  (let [key [:sandbox/action-observation-v1 (get-in item [:identity :tenant]) (:operation-id item)]
        db (ledger/pin-store (ledger/file-ledger directory) expected)]
    (when (ledger/durable? db)
      {:key key :db db :custody custody :payload #(vector expected (:expected journal) key 1 item %)})))

(defn- ^{:stratum 0} install! [{:keys [db key custody payload]} proof permitted?]
  (let [message (payload proof)
        signature (signing/sign custody message)
        entry {:proof proof :signature signature}]
    (when (and (map? signature) (signing/signed? custody message signature) (permitted?)
               (= {:ledger/revision 1} (store/write-entry! db key nil entry)))
      {:ledger/revision 1 :ledger/entry entry})))

(defn- ^{:stratum 0} valid? [item proof]
  (result/matches? (second (schema/action-path (:request item))) item proof))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} allowed? [{:keys [actor fence confirm-result!]} item proof check!]
  (and (held? fence) (valid? item proof) (= item (check!)) (held? fence)
       (= :allow (confirm-result! actor item proof)) (held? fence) (= item (check!)) (held? fence)))

(defn- ^{:stratum 1} exact! [{:keys [db key custody payload]} item row]
  (let [{:keys [proof signature]} (:ledger/entry row)]
    (when (and (valid? item proof) (map? signature)
               (= {:ledger/revision 1 :ledger/entry {:proof proof :signature signature}} row)
               (signing/signed? custody (payload proof) signature)
               (= row (store/confirm-entry! db key row)))
      proof)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retain! [{:keys [fence observe-result!] :as ports} journal row op]
  (try+
    (let [check! #(record/confirm! ports journal row op :claimed)
          item (check!)
          proof (when (and item (held? fence)) (observe-result! item))
          permit? #(allowed? ports item proof check!)
          {:keys [key db] :as context} (when (and proof (permit?)) (state ports journal item))
          prior (when (and db (held? fence)) (store/read-entry db key))
          saved (if (= store/absent prior) (install! context proof permit?) prior)]
      (when (and saved (held? fence) (= proof (exact! context item saved)) (permit?))
        proof))
    (catch java.io.IOException _ nil)))

(defn ^{:stratum 2} recover! [{:keys [fence] :as ports} journal item]
  (try+
    (let [check! #(record/authorized! ports journal (:operation-id item))
          verified (check!)
          {:keys [db key] :as context} (when (and (= item verified) (held? fence)) (state ports journal verified))
          proof (when (and db (held? fence)) (exact! context verified (store/read-entry db key)))]
      (when (and proof (allowed? ports verified proof check!)) proof))
    (catch java.io.IOException _ nil)))

(comment (valid? {} {}))
