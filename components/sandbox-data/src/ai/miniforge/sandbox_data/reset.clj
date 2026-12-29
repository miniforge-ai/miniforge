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
(ns ai.miniforge.sandbox-data.reset
  "Reserve one reset per operation and original revision. Recover by observation."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.readiness :as readiness]
   [ai.miniforge.sandbox-data.seeding :as seeding]
   [ai.miniforge.sandbox-data.storage :as storage]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bind-request [{:keys [scope ticket] :as job} request]
  (assoc job :request request
         :claim-keys [[:example/reset-operation (:operation ticket)] [:example/reset-revision (:revision request)]]
         :claim {:ledger/revision 1
                 :ledger/entry {:action :reset :request request :fingerprint (:fingerprint scope)}}))

(defn- ^{:stratum 0} permitted? [{:keys [authorized? request action]}]
  (and (not (.isInterrupted (Thread/currentThread)))
       (true? (authorized? :reset request))
       (or (= :reset action) (and (not (.isInterrupted (Thread/currentThread)))
                                  (true? (authorized? :read request))))
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} current? [{:keys [db scope request]}]
  (= (:revision request) (:revision (storage/outstanding db scope))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reserve! [{:keys [db claim claim-keys] :as job}]
  (every? (fn [k]
            (and (permitted? job)
                 (= {:ledger/revision 1} (store/write-entry! db k nil (:ledger/entry claim)))))
          claim-keys))

(defn- ^{:stratum 1} confirmed? [{:keys [db claim claim-keys] :as job}]
  (and (seeding/original? job)
       (every? #(and (= claim (store/read-entry db %))
                     (= claim (store/confirm-entry! db % claim))) claim-keys)
       (permitted? job)))

(defn- ^{:stratum 1} advance! [{:keys [db scope baseline request] :as job} next-revision]
  (and (permitted? job)
       (= next-revision (:ledger/revision (storage/replace! db scope baseline (:revision request))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submit! [{:keys [request] :as job} submit!]
  (let [expected (:revision request)
        receipt {:revision (inc expected)}]
    (when (and (permitted? job) (seeding/original? job) (current? job)
               (reserve! job) (current? job) (confirmed? job)
               (= receipt (submit! {:revision expected}))
               (current? job) (confirmed? job))
      receipt)))

(defn ^{:stratum 2} reconcile! [{:keys [db scope baseline request] :as job} read!]
  (when (permitted? job)
    (let [next-revision (inc (:revision request))
          rows (:rows baseline)
          published? (storage/at-baseline? db scope next-revision rows)]
      (when (and (or published? (current? job)) (confirmed? job)
                 (readiness/observed? scope rows next-revision read!)
                 (confirmed? job) (or published? (advance! job next-revision))
                 (storage/at-baseline? db scope next-revision rows) (confirmed? job))
        {:ledger/revision next-revision :fingerprint (:fingerprint scope)}))))
