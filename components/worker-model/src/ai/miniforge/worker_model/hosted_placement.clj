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
(ns ai.miniforge.worker-model.hosted-placement
  "Immutable placement cleanup evidence, ordered before acquisition and launch."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.worker-model.control-ledger :as control]
   [ai.miniforge.worker-model.workload-credential :as credential]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} prefix :worker-model/placement)

(defn- ^{:stratum 0} pending-row [[id rows]]
  (let [acknowledged (into {} (map (juxt #(peek (:ledger/key %)) :ledger/entry)) (remove :ledger/anomaly rows))
        unresolved (into #{} (map #(peek (:ledger/key %))) (filter :ledger/anomaly rows))]
    (when-not (:settled acknowledged)
      (cond-> (merge {:placement/id id :placement/state :pending}
                     (:intent acknowledged) (:lease acknowledged) (:credential acknowledged) (:closing acknowledged))
        (seq unresolved) (assoc :placement/unresolved unresolved)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-placement! [options id f]
  (grant/with-model-admission! (:authority-store options) [(effect/attempt-id [prefix id] 0)]
    (fn [_] (f))))

(defn- ^{:stratum 1} phase-entry [authority-ledger id phase]
  (anomaly/let-ok [stored (ledger/read-entry authority-ledger [prefix id phase])]
    (:ledger/entry stored)))

(defn- ^{:stratum 1} publish! [authority-ledger id phase entry]
  (let [key [prefix id phase]
        write! (ledger/write-entry! authority-ledger key nil entry)]
    (if (anomaly/anomaly? write!)
      (or (control/resume-pending! authority-ledger key entry) write!)
      write!)))

(defn- ^{:stratum 1} close-unconfirmed [authority-ledger id phase marker]
  (let [key [prefix id phase]
        result (ledger/read-entry authority-ledger key)]
    (if (anomaly/anomaly? result)
      (let [replaced (or (control/resume-pending! authority-ledger key marker)
                         (control/replace-pending-create! authority-ledger key marker))]
        (if (:ledger/revision replaced) marker result))
      (:ledger/entry result))))

(defn ^{:stratum 1} pending [{:keys [authority-ledger]}]
  (anomaly/let-ok [rows (control/entries-for authority-ledger prefix)]
    (into [] (keep pending-row) (group-by #(second (:ledger/key %)) rows))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} begin! [{:keys [authority-ledger] :as options} acting request attempt config spend-id]
  (let [id (hash/content-hash [request attempt config spend-id])
        placed-request (assoc request :environment/placement-id id)
        intent {:placement/acting acting :placement/request placed-request :placement/attempt attempt
                :placement/config-digest (hash/content-hash config) :placement/grant-id spend-id}]
    (with-placement! options id
      #(let [key [prefix id :intent]
             existing (ledger/read-entry authority-ledger key)
             result (cond
                      (anomaly/anomaly? existing) (or (control/resume-unconfirmed-create! authority-ledger key intent) existing)
                      (:ledger/revision existing) (credential/denied)
                      :else (publish! authority-ledger id :intent intent))]
         (anomaly/let-ok [confirmed result]
           (when (:ledger/revision confirmed) {:placement/id id :placement/request placed-request}))))))

(defn ^{:stratum 2} record-lease! [{:keys [authority-ledger]} id lease binding]
  (anomaly/let-ok [intent (phase-entry authority-ledger id :intent)]
    (if (and intent
             (= ((juxt :environment/tenant-id :environment/principal-id :environment/run-id :environment/task-id)
                 (:placement/request intent))
                ((juxt :worker/tenant-id :worker/principal-id :worker/run-id :worker/task-id) binding))
             (= (:placement/attempt intent) (:worker/attempt binding))
             (= (:placement/grant-id intent) (:worker/grant-id binding))
             (= (:placement/config-digest intent) (:worker/config-digest binding))
             (= lease (credential/lease-for binding)))
      (publish! authority-ledger id :lease {:placement/lease lease :placement/binding binding})
      (credential/denied))))

(defn ^{:stratum 2} reserve-credential! [{:keys [authority-ledger] :as options} id acting binding credential-id]
  (with-placement! options id
    #(anomaly/let-ok [intent (phase-entry authority-ledger id :intent)
                      attached (phase-entry authority-ledger id :lease)
                      closing (phase-entry authority-ledger id :closing)]
       (if (and (nil? closing) (= acting (:placement/acting intent))
                (= binding (:placement/binding attached))
                (string? credential-id) (re-matches #"[0-9a-f]{64}" credential-id))
         (publish! authority-ledger id :credential
                   {:placement/binding binding :placement/credential-id credential-id})
         (credential/denied)))))

(defn ^{:stratum 2} close! [{:keys [authority-ledger] :as options} id]
  (with-placement! options id
    #(anomaly/let-ok [intent (close-unconfirmed authority-ledger id :intent {:placement/no-acquisition? true})]
       (if intent
         (anomaly/let-ok [_ (publish! authority-ledger id :closing {:placement/closing? true})
                          credential (close-unconfirmed authority-ledger id :credential {:placement/no-credential? true})]
           (merge (select-keys intent [:placement/no-acquisition?])
                  (select-keys credential [:placement/credential-id])))
         (credential/denied)))))

(defn ^{:stratum 2} finish! [{:keys [authority-ledger] :as options} id]
  (with-placement! options id
    #(anomaly/let-ok [closing (phase-entry authority-ledger id :closing)]
       (if closing
         (publish! authority-ledger id :settled {:placement/state :settled})
         (credential/denied)))))
