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
(ns ai.miniforge.sandbox-data.cloning
  "Keep the clone origin beside the destination delivery claim."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.seeding :as seeding]
   [ai.miniforge.sandbox-data.storage :as storage]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} origin-key [:example/clone-origin])

(defn ^{:stratum 0} separate? [ports {:keys [source destination]}]
  (let [from (:ticket source)
        to (:ticket destination)
        src (get-in ports [:source :expected])
        dst (get-in ports [:destination :expected])]
    (and (not= (:operation ports) (:operation from)) (not= (:operation ports) (:operation to))
         (= (:tenant from) (:tenant to)) (= (:target from) (:target to))
         (= (:plan-digest from) (:plan-digest to))
         (every? #(not= (% from) (% to)) [:environment :uid :operation :attempt :run :intent-digest])
         (not= (:credential-digest source) (:credential-digest destination))
         (not= (:storage-id source) (:storage-id destination))
         (every? #(and (string? (% src)) (string? (% dst)) (not= (% src) (% dst)))
                 [:ledger/identity :ledger/generation]))))

(defn- ^{:stratum 0} allowed? [{:keys [db scope] :as origin} {:keys [authorized? action ticket]} request]
  (and (not (.isInterrupted (Thread/currentThread)))
       (true? (authorized? :create-destination ticket))
       (true? (authorized? action ticket))
       (seeding/confirmed? origin)
       (= (:revision request) (:revision (storage/outstanding db scope)))
       (not (.isInterrupted (Thread/currentThread)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} same? [db claim]
  (and (= claim (store/read-entry db origin-key))
       (= claim (store/confirm-entry! db origin-key claim))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} transfer! [origin {:keys [db action] :as job} ports request call!]
  (let [entry {:operation (:operation ports) :request request :source (get-in ports [:source :expected])
               :destination (get-in ports [:destination :expected])}
        claim {:ledger/revision 1 :ledger/entry entry}
        live? #(allowed? origin job request)
        check! (fn [_ _] (and (live?) (same? db claim)))
        target (assoc job :authorized? check!)]
    (when (live?)
      (if (= :seed action)
        (when (and (= [] (store/entries db)) (live?)
                   (= {:ledger/revision 1} (store/write-entry! db origin-key nil entry)))
          (seeding/deliver! target call!))
        (seeding/reconcile! target call!)))))
